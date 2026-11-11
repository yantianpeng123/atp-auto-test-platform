package com.atp.module.env.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import lombok.Data;

/**
 * 数据库连通性测试入参。
 *
 * <p>密码已加密落库且列表接口脱敏，编辑已有配置时前端不会回填密码：
 * 此时传 {@link #id} 且 {@link #password} 留空，服务端按 id 取已存密文解密后测试。
 * 新建配置必须显式填写密码。
 */
@Data
public class DbConnectionTestRequest {

    /** 已有数据库配置 id（tb_test_env_db.id）；编辑场景下用于取回已保存的密码 */
    private String id;

    @NotBlank(message = "请填写主机地址")
    private String host;

    @NotNull(message = "请填写端口")
    private Integer port;

    @NotBlank(message = "请填写库名")
    private String dbName;

    @NotBlank(message = "请填写用户名")
    private String username;

    /** 明文密码；留空且带 id 时由服务端解密已保存的密码 */
    private String password;
}
