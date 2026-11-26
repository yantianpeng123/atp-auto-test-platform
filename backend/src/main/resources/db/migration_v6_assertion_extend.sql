-- ============================================================
-- 断言结果表扩展：支持 JSON Schema 校验与断言别名
-- 适用于存量库；新库直接用 schema.sql 初始化，无需执行本脚本。
-- 本脚本可重复执行。
-- 执行建议：mysql --default-character-set=utf8mb4 -u<user> -p <db> < 本文件
-- ============================================================

-- 1. 期望值/实际值/失败原因可能承载 Schema 文本或较长报文，VARCHAR(500) 不够
ALTER TABLE `tb_execution_assertion`
    MODIFY COLUMN `expected` TEXT NULL COMMENT '期望值（schema 类型时为 Schema 文本）',
    MODIFY COLUMN `actual`   TEXT NULL COMMENT '实际值',
    MODIFY COLUMN `message`  TEXT NULL COMMENT '失败原因';

-- 2. 新增断言别名列（可读描述，报告展示用）
SET @col_exists = (SELECT COUNT(*)
                   FROM information_schema.COLUMNS
                   WHERE TABLE_SCHEMA = DATABASE()
                     AND TABLE_NAME = 'tb_execution_assertion'
                     AND COLUMN_NAME = 'label');
SET @ddl = IF(@col_exists = 0,
              'ALTER TABLE `tb_execution_assertion` ADD COLUMN `label` VARCHAR(200) NULL COMMENT ''断言别名'' AFTER `path`',
              'SELECT 1');
PREPARE stmt FROM @ddl;
EXECUTE stmt;
DEALLOCATE PREPARE stmt;

-- 3. 类型/操作符注释更新（仅注释，无结构变更）
ALTER TABLE `tb_execution_assertion`
    MODIFY COLUMN `type`     VARCHAR(20) NULL COMMENT '断言类型 status/jsonPath/header/body/time/schema',
    MODIFY COLUMN `operator` VARCHAR(20) NULL COMMENT '操作符 eq/notEq/contains/gt/between/regex/in/isNull/valid 等';
