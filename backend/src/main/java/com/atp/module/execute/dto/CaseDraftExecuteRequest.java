package com.atp.module.execute.dto;

import com.atp.module.testcase.dto.StepDTO;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import lombok.Data;

import java.util.List;

/**
 * 草稿试运行入参：直接把前端当前编辑态的步骤交给后端执行，不读取数据库里的用例定义。
 *
 * <p>与 {@link CaseExecuteRequest} 的区别：本请求不依赖 caseId，因此「新建用例未保存」
 * 或「改了但还没保存」都能调试；执行结果<strong>不写入 tb_execution</strong>，
 * 只落 {@code tb_debug_run}（调试留痕，与测试报告完全隔离）。
 */
@Data
public class CaseDraftExecuteRequest {

    /** 目标环境 ID */
    @NotNull(message = "环境ID不能为空")
    private Long envId;

    /** 关联用例 ID：仅用于读取参数化数据集；草稿/新建用例可空（单轮执行） */
    private Long caseId;

    /** 用例名称快照（草稿态取表单值，可空） */
    private String caseName;

    /** 当前编辑态步骤（按 前置→主→后置 顺序） */
    @NotEmpty(message = "步骤不能为空")
    @Size(max = 200, message = "步骤数不能超过 200")
    @Valid
    private List<StepDTO> steps;

    /** 是否留存调试记录：默认 true；传 false 则完全不留痕 */
    private Boolean persist;
}
