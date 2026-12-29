package com.smartledger.mapper;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.smartledger.entity.Bill;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;

/**
 * 账单 Mapper。
 */
public interface BillMapper extends BaseMapper<Bill> {

    String STAT_COLUMNS = "COALESCE(SUM(CASE WHEN bill_type = 1 THEN amount ELSE 0 END), 0) AS income, "
            + "COALESCE(SUM(CASE WHEN bill_type = 0 THEN amount ELSE 0 END), 0) AS expense, "
            + "COALESCE(SUM(CASE WHEN bill_type = 0 THEN 1 ELSE 0 END), 0) AS expenseCount, "
            + "COUNT(*) AS billCount ";

    /** 降序游标导出：同日继续按主键向前翻页，不能跳过同一天的其余记录。 */
    @Select("""
            <script>
            SELECT id, record_date, bill_type, category_code, pay_channel_code, amount, tags, remark, record_text, source
            FROM bill WHERE openid = #{openid} AND deleted = 0
              AND record_date BETWEEN #{start} AND #{end}
            <if test="cursorDate != null">
              AND (record_date &lt; #{cursorDate} OR (record_date = #{cursorDate} AND id &lt; #{cursorId}))
            </if>
            ORDER BY record_date DESC, id DESC LIMIT #{limit}
            </script>
            """)
    List<Bill> selectExportBatch(@Param("openid") String openid, @Param("start") LocalDate start,
                                 @Param("end") LocalDate end, @Param("cursorDate") LocalDate cursorDate,
                                 @Param("cursorId") Long cursorId, @Param("limit") int limit);

    /** 前后两周同分类支出一次聚合，日期区间左闭右开。 */
    @Select("""
            SELECT COALESCE(SUM(CASE WHEN record_date >= #{monday} THEN amount ELSE 0 END), 0) AS thisWeek,
                   COALESCE(SUM(CASE WHEN record_date < #{monday} THEN amount ELSE 0 END), 0) AS lastWeek
            FROM bill WHERE openid = #{openid} AND deleted = 0 AND bill_type = 0 AND category_code = #{code}
              AND record_date >= #{start} AND record_date < #{end}
            """)
    Map<String, Object> selectWeekExpenses(@Param("openid") String openid, @Param("code") String code,
                                           @Param("start") LocalDate start, @Param("monday") LocalDate monday,
                                           @Param("end") LocalDate end);

    /** 历史幂等占用包含已逻辑删除的账单，不走 MyBatis-Plus 自动过滤。 */
    @Select("SELECT id, deleted FROM bill WHERE openid = #{openid} AND request_id = #{requestId}")
    Bill findByRequestId(@Param("openid") String openid, @Param("requestId") String requestId);

    /** 修改或删除前锁定账单，避免并发换图时遗留错误的绑定关系。 */
    @Select("SELECT * FROM bill WHERE id = #{id} AND deleted = 0 FOR UPDATE")
    Bill lockById(@Param("id") Long id);

    /**
     * 月度收支汇总。统计口径：record_date 落在 [start, end)，仅统计未删除记录。
     */
    @Select("SELECT " + STAT_COLUMNS
            + "FROM bill "
            + "WHERE openid = #{openid} AND deleted = 0 "
            + "AND record_date >= #{start} AND record_date < #{end}")
    Map<String, Object> selectMonthStat(@Param("openid") String openid,
                                        @Param("start") LocalDate start,
                                        @Param("end") LocalDate end);

    /** 与明细共用筛选条件和逻辑删除规则，每个有账单的日期只返回一行。 */
    default List<Map<String, Object>> selectDailyStat(QueryWrapper<Bill> query) {
        return selectMaps(query.select("record_date AS billDate", STAT_COLUMNS)
                .groupBy("record_date").orderByAsc("record_date"));
    }

    /**
     * 按分类聚合（分类占比统计）。返回 categoryCode / amount 两列。
     */
    @Select("SELECT category_code AS categoryCode, COALESCE(SUM(amount), 0) AS amount "
            + "FROM bill "
            + "WHERE openid = #{openid} AND deleted = 0 AND bill_type = #{billType} "
            + "AND record_date >= #{start} AND record_date < #{end} "
            + "GROUP BY category_code "
            + "ORDER BY amount DESC")
    List<Map<String, Object>> selectCategoryStat(@Param("openid") String openid,
                                                 @Param("billType") Integer billType,
                                                 @Param("start") LocalDate start,
                                                 @Param("end") LocalDate end);

    /**
     * 按月聚合收支（V3 趋势报表）。统计口径：record_date 落在 [start, end)，仅统计未删除记录。
     * 返回 month(yyyy-MM) / income / expense 三列，无数据的月份不在结果中（由应用层补零）。
     */
    @Select("SELECT DATE_FORMAT(record_date, '%Y-%m') AS month, "
            + "COALESCE(SUM(CASE WHEN bill_type = 1 THEN amount ELSE 0 END), 0) AS income, "
            + "COALESCE(SUM(CASE WHEN bill_type = 0 THEN amount ELSE 0 END), 0) AS expense "
            + "FROM bill "
            + "WHERE openid = #{openid} AND deleted = 0 "
            + "AND record_date >= #{start} AND record_date < #{end} "
            + "GROUP BY DATE_FORMAT(record_date, '%Y-%m')")
    List<Map<String, Object>> selectMonthlyTrend(@Param("openid") String openid,
                                                 @Param("start") LocalDate start,
                                                 @Param("end") LocalDate end);

    /**
     * 取用户近期账单的标签存储串（逗号分隔），供标签联想在应用层聚合频次（V2）。
     */
    @Select("SELECT tags FROM bill "
            + "WHERE openid = #{openid} AND deleted = 0 AND tags IS NOT NULL AND tags <> '' "
            + "ORDER BY id DESC LIMIT 1000")
    List<String> selectTagStrings(@Param("openid") String openid);

    /** 包含已删除行，避免新批次全部被手动删除后误走旧前缀。 */
    @Select("SELECT COUNT(*) FROM bill WHERE openid = #{openid} AND import_id = #{importId}")
    long countImported(@Param("openid") String openid, @Param("importId") Long importId);

    @Update("UPDATE bill SET deleted = 1, update_time = NOW() "
            + "WHERE openid = #{openid} AND import_id = #{importId} AND deleted = 0")
    int deleteImported(@Param("openid") String openid, @Param("importId") Long importId);

    @Update("UPDATE bill SET deleted = 1, update_time = NOW() WHERE openid = #{openid} AND import_id IS NULL "
            + "AND source = 4 AND deleted = 0 AND request_id LIKE CONCAT('imp-', #{importId}, '-%')")
    int deleteLegacyImport(@Param("openid") String openid, @Param("importId") Long importId);
}
