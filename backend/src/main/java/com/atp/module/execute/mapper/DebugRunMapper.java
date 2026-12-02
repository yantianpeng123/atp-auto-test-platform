package com.atp.module.execute.mapper;

import com.atp.module.execute.entity.DebugRun;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;

import java.time.LocalDateTime;

/**
 * 调试运行记录数据访问。对应 tb_debug_run。
 *
 * <p><b>边界约定</b>：本 Mapper 只允许被 {@code DebugRunService} 注入使用；
 * 报告中心（{@code ExecutionMapper}）、看板（{@code DashboardServiceImpl}）、
 * 计划批次、CI 与通知模块一律不得引用，避免调试数据混入测试报告口径。
 */
@Mapper
public interface DebugRunMapper extends BaseMapper<DebugRun> {

    /**
     * 物理删除超期记录。
     *
     * <p>调试记录是流水数据，逻辑删除会让表无限膨胀，故此处物理删除。
     * 注意：只作用于 tb_debug_run，永不触碰 tb_execution。
     */
    @Delete("DELETE FROM tb_debug_run WHERE create_time < #{before}")
    int purgeBefore(@Param("before") LocalDateTime before);

    /**
     * 每个用例只保留最近 N 条（按 create_time 倒序）。
     *
     * <p>用窗口函数一次完成，避免按用例逐个查询。case_id 为空（未保存草稿）的记录不参与，
     * 交给 {@link #purgeBefore(LocalDateTime)} 按时间兜底清理。
     */
    @Delete("""
            DELETE r FROM tb_debug_run r
            JOIN (
                SELECT id FROM (
                    SELECT id, ROW_NUMBER() OVER (PARTITION BY case_id ORDER BY create_time DESC, id DESC) AS rn
                    FROM tb_debug_run
                    WHERE case_id IS NOT NULL
                ) t WHERE t.rn > #{keep}
            ) x ON r.id = x.id
            """)
    int purgeExtraPerCase(@Param("keep") int keep);
}
