-- =============================================
-- 迁移脚本 v4：用例/组件步骤支持「数据库SQL」步骤（step_type=4）
-- 适用：已存在旧表结构的运行数据库（新建库请直接使用 schema.sql）
-- 注意：请对运行库执行一次；脚本对不存在的约束做了幂等处理，但 ALTER ADD COLUMN 重复执行会报错，请勿重复运行。
-- =============================================

-- 1) 用例步骤表：新增「数据库SQL步骤」字段
ALTER TABLE `tb_case_step`
    ADD COLUMN `db_config_id` VARCHAR(64) DEFAULT NULL COMMENT '数据库SQL步骤(step_type=4)引用的环境数据库配置ID' AFTER `regen_each_run`,
    ADD COLUMN `sql_text`     TEXT         COMMENT '数据库SQL步骤(step_type=4)待执行的SQL语句' AFTER `db_config_id`;

-- 2) 组合组件步骤表：
--    2a) 新增「数据库SQL步骤」字段；
--    2b) 补齐生成变量步骤(step_type=3)所需字段（运行库经 v3 脚本建表时漏建，实体已映射，这里对齐 schema.sql 与实体）
ALTER TABLE `tb_api_component_step`
    ADD COLUMN `generator_id`      BIGINT       DEFAULT NULL COMMENT '数据生成器ID(step_type=3时引用)' AFTER `child_component_id`,
    ADD COLUMN `variable_name`     VARCHAR(100) DEFAULT NULL COMMENT '生成值写入的变量名(step_type=3时必填)' AFTER `generator_id`,
    ADD COLUMN `regen_each_run`    TINYINT      NOT NULL DEFAULT 1 COMMENT '每轮是否重新生成 0-否 1-是(step_type=3)' AFTER `variable_name`,
    ADD COLUMN `db_config_id`      VARCHAR(64)  DEFAULT NULL COMMENT '数据库SQL步骤(step_type=4)引用的环境数据库配置ID' AFTER `regen_each_run`,
    ADD COLUMN `sql_text`          TEXT         COMMENT '数据库SQL步骤(step_type=4)待执行的SQL语句' AFTER `db_config_id`;
