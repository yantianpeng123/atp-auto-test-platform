package com.atp.module.execute.core;

import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.common.util.DbPasswordCrypto;
import com.atp.module.env.entity.TestEnvDb;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数据库SQL执行器：直连「被测系统(SUT)的库」执行通用 SQL（SELECT/INSERT/UPDATE/DELETE 等）。
 *
 * <p>关键点：
 * <ul>
 *   <li>连接信息来自环境数据库配置表 {@code tb_test_env_db}，由调用方按步骤的 {@code dbConfigId} 查出后传入；</li>
 *   <li><b>绝不复用平台自身的数据源</b>，而是为 SUT 库单独维护 Hikari 连接池（按配置 id 缓存复用）；</li>
 *   <li>SQL 在执行前已由调用方完成 ${var} 变量替换；</li>
 *   <li>安全护栏：禁止一次多语句、禁止 DDL（DROP/ALTER/CREATE/TRUNCATE 等），避免误删表。</li>
 * </ul>
 */
@Service
@Slf4j
@RequiredArgsConstructor
public class DbExecutorService {

    private final DbPasswordCrypto dbPasswordCrypto;

    /** 连接池缓存：key = 数据库配置 id（tb_test_env_db.id，全局唯一） */
    private final Map<String, HikariDataSource> poolCache = new ConcurrentHashMap<>();

    /** 单次查询最多返回行数，避免大结果集撑爆执行明细 */
    private static final int MAX_QUERY_ROWS = 200;

    /**
     * 执行一条已做过变量替换的 SQL。
     *
     * @param cfg         目标数据库配置（来自 tb_test_env_db，由调用方按 dbConfigId 查出）
     * @param resolvedSql 已用变量池替换后的 SQL
     */
    public SqlExecuteResult executeSql(TestEnvDb cfg, String resolvedSql) {
        guardSql(resolvedSql);
        HikariDataSource ds = getDataSource(cfg);
        try (Connection conn = ds.getConnection();
             PreparedStatement ps = conn.prepareStatement(resolvedSql, Statement.RETURN_GENERATED_KEYS)) {
            boolean isQuery = ps.execute();
            if (isQuery) {
                List<Map<String, Object>> rows = new ArrayList<>();
                try (ResultSet rs = ps.getResultSet()) {
                    ResultSetMetaData md = rs.getMetaData();
                    int cols = md.getColumnCount();
                    while (rs.next() && rows.size() < MAX_QUERY_ROWS) {
                        Map<String, Object> row = new LinkedHashMap<>();
                        for (int i = 1; i <= cols; i++) {
                            row.put(md.getColumnLabel(i), rs.getObject(i));
                        }
                        rows.add(row);
                    }
                }
                return SqlExecuteResult.query(cfg.getName(), rows);
            } else {
                int affected = ps.getUpdateCount();
                List<Object> keys = new ArrayList<>();
                try (ResultSet gk = ps.getGeneratedKeys()) {
                    while (gk.next()) {
                        keys.add(gk.getObject(1));
                    }
                }
                return SqlExecuteResult.update(cfg.getName(), affected, keys);
            }
        } catch (SQLException e) {
            throw new BizException(ResultCode.BAD_REQUEST, "数据库SQL执行失败：" + e.getMessage());
        }
    }

    // ==================== 连接池 ====================

    /** 按配置 id 复用连接池；同一轮多次 SQL 不重复建连 */
    private HikariDataSource getDataSource(TestEnvDb cfg) {
        String key = cfg.getId();
        return poolCache.computeIfAbsent(key, k -> {
            ensureDriver(cfg.getDbType());
            HikariDataSource ds = new HikariDataSource();
            ds.setJdbcUrl(buildJdbcUrl(cfg));
            ds.setUsername(cfg.getUsername());
            // 库中存的是 AES 密文（存量明文会原样返回，兼容平滑迁移）
            ds.setPassword(dbPasswordCrypto.decrypt(cfg.getPassword()));
            ds.setDriverClassName(driverClass(cfg.getDbType()));
            ds.setMaximumPoolSize(2);
            ds.setMinimumIdle(0);
            ds.setConnectionTimeout(5_000);
            ds.setIdleTimeout(300_000);
            ds.setMaxLifetime(600_000);
            ds.setPoolName("atp-sut-" + key);
            return ds;
        });
    }

    private void ensureDriver(String dbType) {
        try {
            Class.forName(driverClass(dbType));
        } catch (ClassNotFoundException e) {
            throw new BizException(ResultCode.BAD_REQUEST,
                    "缺少数据库驱动（" + driverClass(dbType) + "），当前运行环境仅内置 MySQL 驱动");
        }
    }

    private String driverClass(String dbType) {
        String t = dbType == null ? "mysql" : dbType.toLowerCase();
        switch (t) {
            case "postgresql":
            case "postgres":
                return "org.postgresql.Driver";
            case "oracle":
                return "oracle.jdbc.OracleDriver";
            case "mysql":
            default:
                return "com.mysql.cj.jdbc.Driver";
        }
    }

    private String buildJdbcUrl(TestEnvDb cfg) {
        String host = cfg.getHost();
        String port = StringUtils.hasText(cfg.getPort()) ? cfg.getPort() : defaultPort(cfg.getDbType());
        String db = cfg.getDbName();
        String t = cfg.getDbType() == null ? "mysql" : cfg.getDbType().toLowerCase();
        switch (t) {
            case "postgresql":
            case "postgres":
                return String.format("jdbc:postgresql://%s:%s/%s?connectTimeout=5&socketTimeout=300", host, port, db);
            case "oracle":
                return String.format("jdbc:oracle:thin:@%s:%s/%s", host, port, db);
            case "mysql":
            default:
                return String.format(
                        "jdbc:mysql://%s:%s/%s?useSSL=false&serverTimezone=Asia/Shanghai"
                                + "&allowPublicKeyRetrieval=true&connectTimeout=5000&socketTimeout=300000",
                        host, port, db);
        }
    }

    private String defaultPort(String dbType) {
        String t = dbType == null ? "mysql" : dbType.toLowerCase();
        switch (t) {
            case "postgresql":
            case "postgres":
                return "5432";
            case "oracle":
                return "1521";
            case "mysql":
            default:
                return "3306";
        }
    }

    // ==================== 安全护栏 ====================

    /**
     * 校验 SQL 安全性：
     * <ol>
     *   <li>非空；</li>
     *   <li>仅允许单条语句（去掉尾部分号后不得再含分号）；</li>
     *   <li>禁止 DDL（DROP/ALTER/CREATE/TRUNCATE/RENAME/GRANT/REVOKE）。</li>
     * </ol>
     */
    private void guardSql(String sql) {
        if (!StringUtils.hasText(sql)) {
            throw new BizException(ResultCode.BAD_REQUEST, "SQL 语句为空");
        }
        // 去掉块注释与行注释，再做判断
        String noComment = sql.replaceAll("/\\*.*?\\*/", " ")
                .replaceAll("--[^\\n]*", " ")
                .replaceAll("#[^\\n]*", " ");
        // 允许单条语句带一个结尾分号
        String stmt = noComment.replaceAll(";\\s*$", "");
        if (stmt.contains(";")) {
            throw new BizException(ResultCode.BAD_REQUEST, "不支持一次执行多条 SQL（请去掉分号后单独执行）");
        }
        if (stmt.matches("(?i).*\\b(DROP|ALTER|CREATE|TRUNCATE|RENAME|GRANT|REVOKE)\\b.*")) {
            throw new BizException(ResultCode.BAD_REQUEST,
                    "出于安全考虑，数据库SQL步骤禁止执行 DDL 语句（DROP/ALTER/CREATE/TRUNCATE 等）");
        }
    }

    @PreDestroy
    public void destroy() {
        poolCache.values().forEach(ds -> {
            try {
                ds.close();
            } catch (Exception ignored) {
                // 忽略关闭异常
            }
        });
        poolCache.clear();
    }

    // ==================== 模型 ====================

    /** SQL 执行结果：查询返回结果集，更新返回影响行数 + 自增主键 */
    public static class SqlExecuteResult {
        private final boolean query;
        private final String dbName;
        private final List<Map<String, Object>> rows;
        private final int affectedRows;
        private final List<Object> generatedKeys;

        private SqlExecuteResult(boolean query, String dbName, List<Map<String, Object>> rows,
                                 int affectedRows, List<Object> generatedKeys) {
            this.query = query;
            this.dbName = dbName;
            this.rows = rows;
            this.affectedRows = affectedRows;
            this.generatedKeys = generatedKeys;
        }

        public static SqlExecuteResult query(String dbName, List<Map<String, Object>> rows) {
            return new SqlExecuteResult(true, dbName, rows, 0, List.of());
        }

        public static SqlExecuteResult update(String dbName, int affectedRows, List<Object> generatedKeys) {
            return new SqlExecuteResult(false, dbName, List.of(), affectedRows, generatedKeys);
        }

        public boolean isQuery() {
            return query;
        }

        public String getDbName() {
            return dbName;
        }

        public List<Map<String, Object>> getRows() {
            return rows;
        }

        public int getAffectedRows() {
            return affectedRows;
        }

        public List<Object> getGeneratedKeys() {
            return generatedKeys;
        }
    }
}
