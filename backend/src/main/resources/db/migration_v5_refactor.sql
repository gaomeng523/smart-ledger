-- V5 存量库增量迁移。全新库直接使用 schema.sql + data.sql。
-- MySQL 5.6 的 utf8mb4 长索引需开启 innodb_large_prefix、innodb_file_per_table 并使用 Barracuda 文件格式。
-- 先备份并暂停账单写入，使用支持 DELIMITER 的客户端执行。DDL 隐式提交，失败后可修复并重跑。
USE `smart_ledger`;

DROP PROCEDURE IF EXISTS `migrate_v5_refactor`;
DELIMITER $$
CREATE PROCEDURE `migrate_v5_refactor`()
BEGIN
    -- 1. 先建立用户级唯一约束，再移除全局约束。逻辑删除不释放 request_id。
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = DATABASE() AND table_name = 'bill' AND index_name = 'uk_openid_request_id'
    ) THEN
        ALTER TABLE `bill` ADD UNIQUE KEY `uk_openid_request_id` (`openid`, `request_id`);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = DATABASE() AND table_name = 'bill' AND index_name = 'uk_openid_request_id'
        GROUP BY index_name
        HAVING MAX(non_unique) = 0 AND COUNT(sub_part) = 0
           AND GROUP_CONCAT(column_name ORDER BY seq_in_index) = 'openid,request_id'
    ) THEN
        SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'Unexpected index definition: uk_openid_request_id';
    END IF;

    IF EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = DATABASE() AND table_name = 'bill' AND index_name = 'uk_request_id'
    ) THEN
        ALTER TABLE `bill` DROP INDEX `uk_request_id`;
    END IF;

    -- 2. 导入批次与文件指纹均可空，历史数据不推测关联关系。
    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'bill' AND column_name = 'import_id'
    ) THEN
        ALTER TABLE `bill` ADD COLUMN `import_id` BIGINT UNSIGNED DEFAULT NULL COMMENT '导入批次ID' AFTER `image_url`;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = DATABASE() AND table_name = 'bill' AND index_name = 'idx_openid_import_deleted'
    ) THEN
        ALTER TABLE `bill` ADD KEY `idx_openid_import_deleted` (`openid`, `import_id`, `deleted`);
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'import_record' AND column_name = 'file_sha256'
    ) THEN
        ALTER TABLE `import_record` ADD COLUMN `file_sha256` VARCHAR(64) DEFAULT NULL COMMENT '导入文件SHA-256' AFTER `file_name`;
    END IF;

    IF NOT EXISTS (
        SELECT 1 FROM information_schema.statistics
        WHERE table_schema = DATABASE() AND table_name = 'import_record' AND index_name = 'idx_openid_source_hash'
    ) THEN
        ALTER TABLE `import_record` ADD KEY `idx_openid_source_hash` (`openid`, `source_type`, `file_sha256`);
    END IF;
END$$
DELIMITER ;

CALL `migrate_v5_refactor`();
DROP PROCEDURE `migrate_v5_refactor`;

-- 3. 小票路径全局唯一，历史文件的原名、类型与大小未知，保留 NULL。
CREATE TABLE IF NOT EXISTS `upload_file` (
  `id`            BIGINT UNSIGNED NOT NULL AUTO_INCREMENT COMMENT '主键',
  `openid`        VARCHAR(191)    NOT NULL                COMMENT '所属用户',
  `file_path`     VARCHAR(255)    NOT NULL                COMMENT '小票图片路径',
  `original_name` VARCHAR(255)    DEFAULT NULL            COMMENT '原文件名',
  `content_type`  VARCHAR(128)    DEFAULT NULL            COMMENT '文件类型',
  `file_size`     BIGINT UNSIGNED DEFAULT NULL            COMMENT '文件大小(字节)',
  `bound_bill_id` BIGINT UNSIGNED DEFAULT NULL            COMMENT '绑定账单ID',
  `status`        TINYINT         NOT NULL DEFAULT 0      COMMENT '0未绑定 1已绑定 2已清理',
  `create_time`   DATETIME        NOT NULL                COMMENT '创建时间',
  `update_time`   DATETIME        NOT NULL                COMMENT '更新时间',
  PRIMARY KEY (`id`),
  UNIQUE KEY `uk_file_path` (`file_path`),
  KEY `idx_openid_status_create_time` (`openid`, `status`, `create_time`)
) ENGINE=InnoDB ROW_FORMAT=DYNAMIC DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_general_ci COMMENT='小票图片归属表';

-- 4. 在全部账单（含逻辑删除）中按路径查重，重复路径留待人工核实，重跑不覆盖已有归属。
INSERT IGNORE INTO `upload_file`
    (`openid`, `file_path`, `bound_bill_id`, `status`, `create_time`, `update_time`)
SELECT b.`openid`, b.`image_url`, b.`id`, 1, b.`create_time`, b.`update_time`
FROM `bill` b
JOIN (
    SELECT MIN(`id`) AS bill_id
    FROM `bill`
    WHERE `image_url` IS NOT NULL AND TRIM(`image_url`) <> ''
    GROUP BY TRIM(`image_url`)
    HAVING COUNT(*) = 1
) unique_image ON unique_image.bill_id = b.`id`
WHERE TRIM(b.`openid`) <> '';
