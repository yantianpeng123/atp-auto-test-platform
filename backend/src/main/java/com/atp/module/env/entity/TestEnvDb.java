package com.atp.module.env.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 环境数据库配置（与 tb_test_env 一对多）。
 *
 * <p>本表按 id 主键「先物理删除旧行、再插入同 id 新行」做全量替换，以保证用例/组件步骤里
 * 保存的 {@code dbConfigId} 引用不被破坏。因此实体<b>刻意不声明 deleted 字段</b>：
 * application.yml 配了全局 {@code logic-delete-field: deleted}，一旦实体存在同名属性，
 * MyBatis-Plus 会把 remove() 转成 UPDATE deleted=1，随后插入同 id 将触发主键冲突。
 * 数据库列 deleted 仍保留（默认 0），仅由手写 SQL 的 {@code d.deleted = 0} 使用。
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
}
