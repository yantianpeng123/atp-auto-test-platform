package com.atp.module.env.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 环境数据库配置（与 tb_test_env 一对多）
 */
@Data
@TableName("tb_test_env_db")
public class TestEnvDb {

    /** 主键ID（前端生成的稳定标识，步骤引用以此为准），使用 INPUT 避免自增覆盖 */
    @TableId(type = IdType.INPUT)
    private String id;

    private Long envId;

    private String name;

    private String dbType;

    private String host;

    private String port;

    private String dbName;

    private String username;

    private String password;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    /**
     * 逻辑删除标记。注意：本表按 id 主键全量替换（先物理删除旧行再插入同 id 新行），
     * 故不启用 @TableLogic，避免逻辑删除后同 id 再插入触发主键冲突。
     */
    private Integer deleted;
}
