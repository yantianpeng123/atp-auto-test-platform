package com.atp.module.execute.core;

import cn.hutool.json.JSONUtil;
import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.module.env.entity.TestEnv;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.zaxxer.hikari.HikariDataSource;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.sql.Connection;
import java.sql.DatabaseMetaData;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 数据库SQL执行器：直连「被测系统(SUT)的库」执行通用 SQL（SELECT/INSERT/UPDATE/DELETE 等）。
 *
 * <p>关键点：
 * <ul>
 *   <li>连接信息来自环境配置 {@code dbConfig}（JSON 数组，每项一个库），按步骤的 {@code dbConfigId} 定位；</li>
 *   <li><b>绝不复用平台自身的数据源</b>，而是为 SUT 库单独维护 Hikari 连接池（按 envId+dbConfigId 缓存复用）；</li>
 *   <li>SQL 在执行前已由调用方完成 ${var} 变量替换；</li>
 *   <li>安全护栏：禁止一次多语句、禁止 DDL（DROP/ALTER/CREATE/TRUNCATE 等），避免误删表。</li>
 * </ul>
 */
@Service
@Slf4j
public class DbExecutorService {

    private final ObjectMapper objectMapper = new ObjectMapper();

    /** 连接池缓存：key = envId + ":" + dbConfigId */
    private final Map<String, HikariDataSource> poolCache = new ConcurrentHashMap<>();

    /** 单次查询最多返回行数，避免大结果集撑爆执行明细 */
    private static final int MAX_QUERY_ROWS = 200;

    /**
     * 执行一条已做过变量替换的 SQL。
     *
     * @param env        执行环境（从中读取 dbConfig 数组定位目标库）
     * @param dbConfigId 步骤引用的数据库配置 ID（对应环境 dbConfig 数组中的 id）
     * @param resolvedSql 已用变量池替换后的 SQL
     */
    public SqlExecuteResult executeSql(TestEnv env, String dbConfigId, String resolvedSql) {
        DbConfig cfg = resolveConfig(env, dbConfigId);
        guardSql(resolvedSql);
        HikariDataSource ds = getDataSource(env.getId(), cfg);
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

    // ==================== 配置解析 ====================

    /** 从环境的 dbConfig（JSON 数组，兼容旧版单对象）中解析出所有库配置 */
    private List<DbConfig> parseConfigs(String dbConfigJson) {
        List<DbConfig> list = new ArrayList<>();
        if (!StringUtils.hasText(dbConfigJson)) {
            return list;
        }
        try {
            JsonNode root = objectMapper.readTree(dbConfigJson);
            if (root.isObject()) {
                list.add(objectMapper.convertValue(root, DbConfig.class));
            } else if (root.isArray()) {
                for (JsonNode n : root) {
                    list.add(objectMapper.convertValue(n, DbConfig.class));
                }
            }
        } catch (Exception e) {
            throw new BizException(ResultCode.BAD_REQUEST, "环境数据库配置解析失败：" + e.getMessage());
        }
        return list;
    }

    private DbConfig resolveConfig(TestEnv env, String dbConfigId) {
        if (env == null || !StringUtils.hasText(env.getDbConfig())) {
            throw new BizException(ResultCode.BAD_REQUEST, "当前环境未配置数据库信息");
        }
        return parseConfigs(env.getDbConfig()).stream()
                .filter(d -> Objects.equals(d.getId(), dbConfigId))
                .findFirst()
                .orElseThrow(() -> new BizException(ResultCode.BAD_REQUEST,
                        "未找到对应的数据库配置（dbConfigId=" + dbConfigId + "），请检查环境配置"));
    }

    // ==================== 连接池 ====================

    /** 按 envId+dbConfigId 复用连接池；同一轮多次 SQL 不重复建连 */
    private HikariDataSource getDataSource(Long envId, DbConfig cfg) {
        String key = envId + ":" + cfg.getId();
        return poolCache.computeIfAbsent(key, k -> {
            ensureDriver(cfg.getDbType());
            HikariDataSource ds = new HikariDataSource();
            ds.setJdbcUrl(buildJdbcUrl(cfg));
            ds.setUsername(cfg.getUsername());
            ds.setPassword(cfg.getPassword());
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

    private String buildJdbcUrl(DbConfig cfg) {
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

    /** 环境数据库配置（与前端 dbConfig 数组项字段一致） */
    @lombok.Data
    public static class DbConfig {
        public String id;
        public String name;
        public String dbType;
        public String host;
        public String port;
        public String dbName;
        public String username;
        public String password;
    }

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
