package com.atp.module.env.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 环境数据库配置出参（含所属环境名称）。
 *
 * <p>出于安全不返回密码：密码在库中以 AES 密文存储，仅执行 SQL / 测试连接时由服务端解密，
 * 列表接口只暴露 {@link #hasPassword} 供前端判断「是否已保存密码」。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DbConfigInfo {

    private String id;

    private Long envId;

    private String envName;

    private String name;

    private String dbType;

    private String host;

    private String port;

    private String dbName;

    private String username;

    /** 是否已保存密码（0/1）；前端编辑时留空密码即表示沿用原值 */
    private Boolean hasPassword;
}
