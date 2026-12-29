package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.ImportRecord;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * 导入批次 Mapper。
 */
public interface ImportRecordMapper extends BaseMapper<ImportRecord> {

    /** 同一用户的批次登记串行化，哈希索引不做永久唯一，允许撤销后重导。 */
    @Select("SELECT id FROM `user` WHERE openid = #{openid} FOR UPDATE")
    Long lockOwner(@Param("openid") String openid);

    @Select("SELECT id FROM import_record WHERE openid = #{openid} AND source_type = #{source} "
            + "AND file_sha256 = #{hash} AND status IN (0, 1, 2) LIMIT 1")
    Long findActive(@Param("openid") String openid, @Param("source") String source, @Param("hash") String hash);

    @Select("SELECT * FROM import_record WHERE id = #{id} FOR UPDATE")
    ImportRecord lockById(@Param("id") Long id);

    @Update("UPDATE import_record SET success_count = #{success}, status = #{status}, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND status = 0")
    int progress(@Param("id") Long id, @Param("openid") String openid, @Param("success") int success,
                 @Param("status") int status);

    @Update("UPDATE import_record SET status = 2, fail_count = total_count - success_count, "
            + "fail_detail = CONCAT('写入中断，未提交的记录未入账。', COALESCE(fail_detail, '')), update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND status = 0")
    int interrupt(@Param("id") Long id, @Param("openid") String openid);

    /** 进程退出或补偿事务失败时回收停滞批次，进度更新与超时判定均使用数据库时钟。 */
    @Update("UPDATE import_record SET status = 2, fail_count = total_count - success_count, "
            + "fail_detail = CONCAT('导入超时，未提交的记录未入账。', COALESCE(fail_detail, '')), update_time = NOW() "
            + "WHERE status = 0 AND update_time < DATE_SUB(NOW(), INTERVAL 1 HOUR) LIMIT 100")
    int recoverStalled();

    @Update("UPDATE import_record SET status = 3, update_time = NOW() "
            + "WHERE id = #{id} AND openid = #{openid} AND status IN (1, 2)")
    int revoke(@Param("id") Long id, @Param("openid") String openid);
}
