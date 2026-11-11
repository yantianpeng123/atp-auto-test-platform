package com.atp.module.env.mapper;

import com.atp.module.env.entity.TestEnvDb;
import com.atp.module.env.vo.DbConfigInfo;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 环境数据库配置 Mapper
 */
public interface TestEnvDbMapper extends BaseMapper<TestEnvDb> {

    /**
     * 按项目（可选过滤到某环境）查询数据库配置列表，并带上所属环境名称。
     * 注意：自定义 SQL 不受 @TableLogic 自动过滤影响，需手动过滤 deleted。
     *
     * <p><b>安全</b>：列表接口不返回密码（明文或密文都不返回），只给 hasPassword 标记，
     * 前端据此提示「已保存，留空表示不修改」；真实密码仅在执行 SQL / 连通性测试时由服务端解密使用。
     */
    @Select("<script>" +
            "SELECT d.id, d.env_id AS envId, e.name AS envName, d.name, d.db_type AS dbType, " +
            "       d.host, d.port, d.db_name AS dbName, d.username, " +
            "       CASE WHEN d.password IS NULL OR d.password = '' THEN 0 ELSE 1 END AS hasPassword " +
            "FROM tb_test_env_db d " +
            "LEFT JOIN tb_test_env e ON d.env_id = e.id " +
            "WHERE d.deleted = 0 AND e.deleted = 0 " +
            "  AND e.project_id = #{projectId} " +
            "<if test='envId != null'> AND d.env_id = #{envId} </if> " +
            "ORDER BY d.env_id, d.id" +
            "</script>")
    List<DbConfigInfo> selectByProject(@Param("projectId") Long projectId, @Param("envId") Long envId);
}
