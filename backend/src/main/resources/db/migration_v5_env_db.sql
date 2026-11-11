-- =============================================
-- 迁移脚本 v5：数据库配置从 tb_test_env.db_config（JSON 列）迁移到独立表 tb_test_env_db
-- 适用：已存在旧表结构的运行数据库（新建库请直接使用 schema.sql）
-- 说明：
--   1) 本脚本仅新建 tb_test_env_db 表，并把 tb_test_env 上的旧 db_config JSON 列删掉；
--   2) 若运行库此前已在 dev 阶段录入过 db_config 数据，删除列会丢失这些数据；
--      本平台该能力尚未正式发布，dev 库直接重建即可；如确需保留，请先手动将 JSON 转为 tb_test_env_db 行。
--   3) 脚本对“列是否已存在”做了守卫，可重复执行不会报错（CREATE TABLE 用 IF NOT EXISTS）。
--   4) 密码加密（v5 之后）：新增/编辑环境时密码以 AES-GCM 密文 ENC(v1:...) 落库，
--      列表接口只返回 hasPassword 标记，不返回密码明文或密文。
--      存量明文密码【无需刷数】：执行引擎解密时对非 ENC(...) 值原样返回，
--      用户下次保存该环境时自动转为密文。VARCHAR(255) 足够容纳密文，无需改列类型。
--      生产环境务必通过环境变量 ATP_DB_PASSWORD_KEY 显式配置密钥；
--      更换密钥前必须先用旧密钥解密存量数据，否则旧密文无法解开。
-- =============================================

-- 1) 新建环境数据库配置表
CREATE TABLE IF NOT EXISTS `tb_test_env_db`
(
    `id`          VARCHAR(64)  NOT NULL COMMENT '主键ID（前端生成的稳定标识，步骤引用以此为准）',
    `env_id`      BIGINT       NOT NULL COMMENT '所属环境ID',
    `name`        VARCHAR(50)  DEFAULT NULL COMMENT '配置名称，如：主库 / 从库',
    `db_type`     VARCHAR(20)  DEFAULT 'mysql' COMMENT '数据库类型 mysql/oracle/postgresql',
    `host`        VARCHAR(255) NOT NULL COMMENT '主机地址',
    `port`        VARCHAR(20)  DEFAULT NULL COMMENT '端口',
    `db_name`     VARCHAR(255) DEFAULT NULL COMMENT '库名',
    `username`    VARCHAR(100) DEFAULT NULL COMMENT '用户名',
    `password`    VARCHAR(255) DEFAULT NULL COMMENT '密码（AES-GCM 密文 ENC(v1:...)；兼容存量明文）',
    `create_time` DATETIME     DEFAULT CURRENT_TIMESTAMP,
    `update_time` DATETIME     DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    `deleted`     TINYINT      DEFAULT 0,
    PRIMARY KEY (`id`),
    KEY `idx_env` (`env_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='环境数据库配置表';

-- 2) 删除 tb_test_env 上已废弃的 db_config 列（若列已不存在则跳过，避免报错）
SET @col_exists = (
    SELECT COUNT(*) FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'tb_test_env'
      AND column_name = 'db_config'
);
SET @drop_sql = IF(@col_exists > 0, 'ALTER TABLE tb_test_env DROP COLUMN db_config', 'SELECT 1');
PREPARE stmt_drop FROM @drop_sql;
EXECUTE stmt_drop;
DEALLOCATE PREPARE stmt_drop;
