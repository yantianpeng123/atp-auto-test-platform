package com.atp.module.execute.entity;

import com.baomidou.mybatisplus.annotation.FieldFill;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableLogic;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 调试运行记录（草稿试运行留痕）。对应 tb_debug_run。
 *
 * <p><b>与 {@link Execution} 完全隔离</b>：本表只服务「调试」场景，不参与报告中心、看板统计、
 * 计划批次、CI 门禁与通知；任何查询测试报告的逻辑都不得读取本表，本表也不得写入 tb_execution。
 * 隔离约定见 docs/debug-run-design.md。
 *
 * <p>只存摘要 + 两份 JSON 快照（步骤定义 / 执行结果），不拆明细子表：
 * 调试场景的诉求是「回看这一次」，不是「SQL 级统计」，单表足够且维护成本最低。
 */
@Data
@TableName("tb_debug_run")
public class DebugRun {

    @TableId(type = IdType.AUTO)
    private Long id;

    /** 项目ID（归属校验依据） */
    private Long projectId;

    /** 用例ID：草稿/新建未保存时为 NULL */
    private Long caseId;

    /** 用例名称快照（草稿态取表单里的名字） */
    private String caseName;

    private Long envId;

    private String envName;

    /** 调试人ID */
    private Long userId;

    /** SUCCESS / FAILED */
    private String status;

    private Integer totalRounds;
    private Integer totalSteps;
    private Integer passedSteps;
    private Integer failedSteps;

    private Long durationMs;

    /** 步骤定义 SHA-256：用于判断两次调试是否为同一版草稿 */
    private String draftHash;

    /** 步骤定义快照（CaseStepVO 列表 JSON） */
    private String draftJson;

    /** 执行结果快照（CaseExecuteVO JSON，响应体已截断） */
    private String resultJson;

    @TableField(fill = FieldFill.INSERT)
    private LocalDateTime createTime;

    @TableField(fill = FieldFill.INSERT_UPDATE)
    private LocalDateTime updateTime;

    @TableLogic
    private Integer deleted;
}
