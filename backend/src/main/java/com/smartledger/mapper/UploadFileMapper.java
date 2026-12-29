package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.UploadFile;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 小票图片归属表 Mapper。
 */
public interface UploadFileMapper extends BaseMapper<UploadFile> {

    @Select("SELECT * FROM upload_file WHERE file_path = #{path}")
    UploadFile findByPath(@Param("path") String path);

    /** 锁定元数据，避免两笔账单同时占用同一张图片。 */
    @Select("SELECT * FROM upload_file WHERE file_path = #{path} FOR UPDATE")
    UploadFile lockByPath(@Param("path") String path);

    @Update("UPDATE upload_file SET status = 1, bound_bill_id = #{billId}, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND status = 0 AND bound_bill_id IS NULL")
    int bind(@Param("id") Long id, @Param("openid") String openid, @Param("billId") Long billId);

    @Update("UPDATE upload_file SET status = 0, bound_bill_id = NULL, update_time = NOW() "
            + "WHERE file_path = #{path} AND openid = #{openid} AND bound_bill_id = #{billId} AND status = 1")
    int unbind(@Param("path") String path, @Param("openid") String openid, @Param("billId") Long billId);

    @Select("SELECT id, file_path FROM upload_file WHERE openid = #{openid} AND BINARY openid = #{openid} "
            + "AND status IN (0, 1) FOR UPDATE")
    List<UploadFile> lockForReset(@Param("openid") String openid);

    @Update("UPDATE upload_file SET status = 2, bound_bill_id = NULL, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND status IN (0, 1)")
    int markCleaned(@Param("id") Long id, @Param("openid") String openid);

    /** 分批扫描，更新时再确认图片尚未绑定。 */
    @Select("SELECT id, file_path FROM upload_file WHERE status = 0 AND create_time < #{cutoff} ORDER BY id LIMIT 500")
    List<UploadFile> findExpired(@Param("cutoff") LocalDateTime cutoff);

    @Update("UPDATE upload_file SET status = 2, update_time = NOW() "
            + "WHERE id = #{id} AND status = 0 AND bound_bill_id IS NULL AND create_time < #{cutoff}")
    int expire(@Param("id") Long id, @Param("cutoff") LocalDateTime cutoff);
}
