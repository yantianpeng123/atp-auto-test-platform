package com.atp.module.env.dto;

import lombok.Data;

/**
 * 环境数据库配置项（环境保存时随环境一起提交，先删后插到 tb_test_env_db）。
 * 与前端 DbConfig 结构一致；id 由前端生成保持稳定，保证步骤引用不被破坏。
 */
@Data
public class DbConfigItem {

    /** 配置唯一标识（前端生成，如 db_x7f3），步骤引用的就是它 */
    private String id;

    /** 显示名称，如：主库 / 从库 */
    private String name;

    /** 数据库类型：mysql / oracle / postgresql，默认 mysql */
    private String dbType;

    private String host;

    private String port;

    private String dbName;

    private String username;

    private String password;
}
