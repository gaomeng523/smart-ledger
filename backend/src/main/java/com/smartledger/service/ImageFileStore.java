package com.smartledger.service;

import com.smartledger.common.enums.ErrorCode;
import com.smartledger.common.exception.BizException;
import com.smartledger.service.ImageStorageService.StoredImage;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.web.multipart.MultipartFile;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 账单图片落盘：校验格式与大小，按「年/月」分目录存储，返回相对访问地址。
 */
@Slf4j
@Component
class ImageFileStore {

    /** 小票图片地址白名单：只接受本站上传目录生成的路径，避免写入外链 */
    private static final Pattern IMAGE_PATH = Pattern.compile(
            "/uploads/\\d{4}/(?:0[1-9]|1[0-2])/[0-9a-f]{32}\\.(?:jpg|jpeg|png|webp|gif)");
    private static final Map<String, String> MIME_TYPES = Map.of(
            "jpg", "image/jpeg",
            "jpeg", "image/jpeg",
            "png", "image/png",
            "webp", "image/webp",
            "gif", "image/gif");
    private static final int MAX_SIZE = 5 * 1024 * 1024;

    private final Path root;

    ImageFileStore(@Value("${smartledger.upload.dir:./uploads}") String uploadDir) {
        root = Path.of(uploadDir).toAbsolutePath().normalize();
    }

    void validatePath(String url) {
        if (url == null || !IMAGE_PATH.matcher(url).matches()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片地址不合法");
        }
    }

    /**
     * 保存图片并返回地址与内容，便于调用方直接送去识别，避免二次读盘。
     */
    StoredImage write(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new BizException(ErrorCode.PARAM_ERROR, "请选择要上传的图片");
        }
        // 1. 校验实际长度与文件头，不信任客户端声明的 MIME
        checkSize(file.getSize());
        String name = file.getOriginalFilename();
        String ext = resolveExt(name);
        if (name == null || name.length() > 255 || !MIME_TYPES.containsKey(ext)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片名称过长或格式不支持");
        }
        LocalDate now = LocalDate.now();
        String url = String.format(Locale.ROOT, "/uploads/%04d/%02d/%s.%s", now.getYear(), now.getMonthValue(),
                UUID.randomUUID().toString().replace("-", ""), ext);
        boolean created = false;
        try {
            byte[] bytes;
            try (InputStream input = file.getInputStream()) {
                bytes = input.readNBytes(MAX_SIZE + 1);
            }
            checkSize(bytes.length);
            if (!matchesMagic(bytes, ext)) {
                throw new BizException(ErrorCode.PARAM_ERROR, "图片内容与扩展名不匹配");
            }

            // 2. 逐层校验目录，独占创建文件，避免覆盖已有文件或跟随符号链接
            Path target = resolve(url, true);
            try (OutputStream output = Files.newOutputStream(target, StandardOpenOption.CREATE_NEW,
                    StandardOpenOption.WRITE, LinkOption.NOFOLLOW_LINKS)) {
                created = true;
                output.write(bytes);
            }
            return new StoredImage(url, MIME_TYPES.get(ext), bytes);
        } catch (IOException e) {
            if (created) {
                deleteQuietly(url);
            }
            log.warn("图片保存失败: {}", e.getClass().getSimpleName());
            throw new BizException(ErrorCode.SYSTEM_ERROR, "图片保存失败，请重试");
        }
    }

    StoredImage read(String url) {
        try (InputStream input = Files.newInputStream(resolve(url, false), LinkOption.NOFOLLOW_LINKS)) {
            byte[] bytes = input.readNBytes(MAX_SIZE + 1);
            checkSize(bytes.length);
            return new StoredImage(url, MIME_TYPES.get(resolveExt(url)), bytes);
        } catch (NoSuchFileException e) {
            throw new BizException(ErrorCode.NOT_FOUND, "图片不存在");
        } catch (IOException e) {
            throw new BizException(ErrorCode.SYSTEM_ERROR, "图片读取失败");
        }
    }

    void deleteQuietly(String url) {
        try {
            Files.deleteIfExists(resolve(url, false));
        } catch (NoSuchFileException ignored) {
            // 文件已不存在，重复清理视为成功
        } catch (IOException | RuntimeException e) {
            log.warn("小票图片清理失败: {}", e.getClass().getSimpleName());
        }
    }

    /**
     * 将相对地址解析为磁盘路径。逐级检查真实路径，拒绝目录穿越、符号链接和目录联接。
     */
    private Path resolve(String url, boolean create) throws IOException {
        validatePath(url);
        if (create) {
            Files.createDirectories(root);
        }
        if (Files.isSymbolicLink(root)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片目录不合法");
        }
        Path base = root.toRealPath();
        Path relative = Path.of(url.substring("/uploads/".length()));
        Path dir = base;
        for (Path part : relative.getParent()) {
            dir = dir.resolve(part);
            if (create && Files.notExists(dir, LinkOption.NOFOLLOW_LINKS)) {
                Files.createDirectories(dir);
            }
            if (Files.isSymbolicLink(dir) || !dir.toRealPath().equals(dir) || !dir.startsWith(base)) {
                throw new BizException(ErrorCode.PARAM_ERROR, "图片目录不合法");
            }
        }
        Path target = dir.resolve(relative.getFileName()).normalize();
        if (!target.startsWith(base) || Files.isSymbolicLink(target)) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片地址不合法");
        }
        if (!create && (!target.toRealPath().equals(target) || !Files.isRegularFile(target, LinkOption.NOFOLLOW_LINKS))) {
            throw new BizException(ErrorCode.NOT_FOUND, "图片不存在");
        }
        return target;
    }

    private void checkSize(long size) {
        if (size > MAX_SIZE) {
            throw new BizException(ErrorCode.PARAM_ERROR, "图片不能超过 5MB");
        }
    }

    /**
     * 校验文件头，防止把任意文件改扩展名后上传。
     */
    private boolean matchesMagic(byte[] b, String ext) {
        if (b == null || b.length < 12) {
            return false;
        }
        String header = HexFormat.of().formatHex(b, 0, 12);
        return switch (ext) {
            case "jpg", "jpeg" -> header.startsWith("ffd8ff");
            case "png" -> header.startsWith("89504e470d0a1a0a");
            case "gif" -> header.startsWith("474946383761") || header.startsWith("474946383961");
            case "webp" -> header.startsWith("52494646") && header.endsWith("57454250");
            default -> false;
        };
    }

    private String resolveExt(String name) {
        if (name == null) {
            return "";
        }
        int dot = name.lastIndexOf('.');
        return dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
    }
}
