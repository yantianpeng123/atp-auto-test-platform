package com.atp.module.dashboard.mapper;

import com.atp.module.execute.entity.Execution;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Mapper;

/**
 * 看板数据访问：直接复用 MyBatis-Plus 的 {@link BaseMapper}，不再编写自定义 SQL / XML。
 *
 * <p>看板的全部统计在 {@code DashboardServiceImpl} 中用 {@code QueryWrapper} 构造条件，
 * 通过 {@code selectMaps}（GROUP BY 聚合）、{@code selectList}（明细）与
 * {@code selectCount}（计数）执行，返回项目内的类型化 VO。
 *
 * <p>约定：
 * <ul>
 *   <li>{@code Execution.deleted} 标注 {@code @TableLogic}，BaseMapper 内置方法会自动附加
 *       {@code deleted = 0}，无需在每个条件里手写；</li>
 *   <li>时间口径用 {@code apply("COALESCE(start_time, create_time) >= {0}", since)} 表达，
 *       兼容早期未写 start_time 的执行记录，{@code {0}} 由 MP 绑定为预编译参数；</li>
 *   <li>计划名 / 模块名改用 {@code selectBatchIds} 批量补齐，等价于原来的 LEFT JOIN，
 *       且同样自动排除已逻辑删除的行；</li>
 *   <li>TopN 用 {@code last("LIMIT n")}，n 在 Service 侧钳制为 [1, 50] 的整数，无注入风险。</li>
 * </ul>
 */
@Mapper
public interface DashboardMapper extends BaseMapper<Execution> {
}
