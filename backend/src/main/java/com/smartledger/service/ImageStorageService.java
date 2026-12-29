package com.smartledger.service;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.entity.UploadFile;
import com.smartledger.mapper.UploadFileMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.util.StringUtils;
import org.springframework.web.multipart.MultipartFile;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;

/**
 * 小票图片归属服务，负责上传登记、授权读取、账单绑定与提交后清理。
 */
@Service
@RequiredArgsConstructor
public class ImageStorageService {

    private final ImageFileStore files;
    private final UploadFileMapper uploadFileMapper;

    /**
     * 保存图片并返回地址与内容。单独提交归属记录，确保 OCR 失败后仍可手动记账。
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, rollbackFor = Exception.class)
    public StoredImage store(String openid, MultipartFile file) {
        // 1. 先校验并落盘，再登记上传归属
        StoredImage image = files.write(file);
        try {
            UploadFile record = new UploadFile();
            record.setOpenid(openid);
            record.setFilePath(image.url());
            record.setOriginalName(file.getOriginalFilename());
            record.setContentType(image.mimeType());
            record.setFileSize((long) image.bytes().length);
            record.setStatus(0);
            if (uploadFileMapper.insert(record) != 1) {
                throw new BizException(ErrorCode.SYSTEM_ERROR, "图片登记失败");
            }

            // 2. 插入失败立即补偿，事务最终回滚时也清理未登记的文件
            if (TransactionSynchronizationManager.isSynchronizationActive()) {
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void afterCompletion(int status) {
                        if (status == STATUS_ROLLED_BACK) {
                            files.deleteQuietly(image.url());
                        }
                    }
                });
            }
            return image;
        } catch (RuntimeException e) {
            files.deleteQuietly(image.url());
            throw e;
        }
    }

    public StoredImage readOwnedImage(String openid, String path) {
        files.validatePath(path);
        requireOwned(uploadFileMapper.findByPath(path), openid, ErrorCode.NOT_FOUND);
        return files.read(path);
    }

    private void requireOwned(UploadFile record, String openid, ErrorCode missing) {
        if (record == null || record.getStatus() == null || record.getStatus() == 2) {
            throw new BizException(missing, "图片不存在");
        }
        if (!openid.equals(record.getOpenid())) {
            throw new BizException(ErrorCode.FORBIDDEN, "无权访问该图片");
        }
    }

    /** 与账单写入同一事务，已绑定本账单的图片允许重复提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void bind(String openid, String path, Long billId) {
        files.validatePath(path);
        UploadFile record = uploadFileMapper.lockByPath(path);
        requireOwned(record, openid, ErrorCode.PARAM_ERROR);
        if (billId == null) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "账单未保存");
        }
        if (record.getStatus() == 1 && billId.equals(record.getBoundBillId())) {
            return;
        }
        if (record.getStatus() != 0 || uploadFileMapper.bind(record.getId(), openid, billId) != 1) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片已被其他账单绑定");
        }
    }

    /** 只解除当前用户、当前账单的绑定，兼容尚未回填的历史图片。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void unbind(String openid, String path, Long billId) {
        if (StringUtils.hasText(path)) {
            uploadFileMapper.unbind(path, openid, billId);
        }
    }

    /** 用户重置时先标记不可访问，物理删除延后到事务成功提交。 */
    @Transactional(propagation = Propagation.MANDATORY)
    public void reset(String openid) {
        List<String> paths = new ArrayList<>();
        for (UploadFile record : uploadFileMapper.lockForReset(openid)) {
            if (uploadFileMapper.markCleaned(record.getId(), openid) == 1) {
                paths.add(record.getFilePath());
            }
        }
        deleteAfterCommit(paths);
    }

    /** 每小时清理一批超过 24 小时仍未绑定的小票，条件更新避免误删刚绑定的图片。 */
    @Scheduled(cron = "0 17 * * * *")
    @Transactional(rollbackFor = Exception.class)
    public void cleanupExpired() {
        LocalDateTime cutoff = LocalDateTime.now().minusHours(24);
        List<String> paths = new ArrayList<>();
        for (UploadFile record : uploadFileMapper.findExpired(cutoff)) {
            if (uploadFileMapper.expire(record.getId(), cutoff) == 1) {
                paths.add(record.getFilePath());
            }
        }
        deleteAfterCommit(paths);
    }

    private void deleteAfterCommit(List<String> paths) {
        if (!paths.isEmpty()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    paths.forEach(files::deleteQuietly);
                }
            });
        }
    }

    /**
     * 已落盘的图片：相对地址、MIME 类型、原始字节。
     */
    public record StoredImage(String url, String mimeType, byte[] bytes) {
    }
}
