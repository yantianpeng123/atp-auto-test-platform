-- ============================================================
-- 调试运行记录表（草稿试运行留痕）
-- 适用于存量库；新库直接用 schema.sql 初始化，无需执行本脚本。
-- 本脚本可重复执行。
--
-- 隔离声明：
--   1. 本表只服务「调试」场景，任何测试报告 / 看板 / 计划批次 / CI / 通知
--      的查询都不得读取本表；
--   2. 本表不写 tb_execution，也不被 tb_execution 引用（无外键、无 id 共用）；
--   3. 清理只作用于本表。
-- 执行建议：mysql --default-character-set=utf8mb4 -u<user> -p <db> < 本文件
-- ============================================================

CREATE TABLE IF NOT EXISTS `tb_debug_run`
(
    `id`           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键ID',
    `project_id`   BIGINT       NOT NULL COMMENT '项目ID',
    `case_id`      BIGINT       DEFAULT NULL COMMENT '用例ID（未保存的草稿为NULL）',
    `case_name`    VARCHAR(200) DEFAULT NULL COMMENT '用例名称快照',
    `env_id`       BIGINT       DEFAULT NULL COMMENT '执行环境ID',
    `env_name`     VARCHAR(50)  DEFAULT NULL COMMENT '执行环境名称快照',
    `user_id`      BIGINT       DEFAULT NULL COMMENT '调试人ID',
    `status`       VARCHAR(20)  DEFAULT NULL COMMENT 'SUCCESS/FAILED',
    `total_rounds` INT          DEFAULT 1 COMMENT '总轮次',
    `total_steps`  INT          DEFAULT 0 COMMENT '总步骤数',
    `passed_steps` INT          DEFAULT 0 COMMENT '通过步骤数',
    `failed_steps` INT          DEFAULT 0 COMMENT '失败步骤数',
    `duration_ms`  BIGINT       DEFAULT 0 COMMENT '耗时毫秒',
    `draft_hash`   CHAR(64)     DEFAULT NULL COMMENT '步骤定义SHA-256（判断是否为同一版草稿）',
    `draft_json`   LONGTEXT COMMENT '步骤定义快照（JSON）',
    `result_json`  LONGTEXT COMMENT '执行结果快照（JSON，响应体已截断）',
    `create_time`  DATETIME     DEFAULT CURRENT_TIMESTAMP COMMENT '创建时间',
    `update_time`  DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '更新时间',
    `deleted`      TINYINT      DEFAULT 0 COMMENT '逻辑删除 0-有效 1-删除',
    PRIMARY KEY (`id`),
    KEY `idx_project_time` (`project_id`, `create_time`),
    KEY `idx_case_time` (`case_id`, `create_time`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='调试运行记录表（与执行报告隔离）';
