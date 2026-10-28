package com.atp.module.env.vo;

import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

/**
 * 环境数据库配置出参（含所属环境名称）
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

    private String password;
}
