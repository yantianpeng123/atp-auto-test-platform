package com.atp.module.execute.vo;

import com.atp.module.testcase.vo.CaseStepVO;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 调试运行记录详情：摘要 + 当时的步骤定义 + 当时的执行结果。
 *
 * <p>结果按 {@link CaseExecuteVO} 反序列化返回，前端可直接复用「调试结果」那套渲染，
 * 不需要为调试历史再写一份视图。
 */
@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class DebugRunDetailVO {

    private Long debugRunId;

    private Long caseId;

    private String caseName;

    private Long envId;

    private String envName;

    private String status;

    private Integer totalRounds;
    private Integer totalSteps;
    private Integer passedSteps;
    private Integer failedSteps;

    private Long durationMs;

    private String draftHash;

    private LocalDateTime createTime;

    /** 当时的步骤定义快照（可用于「恢复这版草稿」） */
    private List<CaseStepVO> steps;

    /** 当时的执行结果快照 */
    private CaseExecuteVO result;
}
