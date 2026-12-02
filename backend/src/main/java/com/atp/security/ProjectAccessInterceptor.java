package com.atp.security;

import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.module.project.entity.ProjectMember;
import com.atp.module.project.enums.ProjectRole;
import com.atp.module.project.mapper.ProjectMemberMapper;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.servlet.HandlerInterceptor;

import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 项目级 RBAC 门禁（接口层统一拦截）。
 *
 * <p>此前只有 {@code ProjectController} 与 notify/ci 的 Service 做了角色校验，
 * 其余业务接口仅靠前端 {@code v-role} 指令隐藏菜单/按钮，直接调 API 即可越权。
 * 本拦截器对所有 {@code /api/**} 请求做统一校验，是「服务端真正的一把锁」。
 *
 * <p>项目上下文来自前端请求头 {@value #HEADER_PROJECT_ID}（当前选中项目），
 * 也可由 {@code projectId} 查询参数提供。<b>请求头不能被用来提权</b>：服务端始终按
 * 「当前登录用户 + 该项目」重查 {@code tb_project_member} 得到真实角色。
 *
 * <p>权限矩阵（与 {@code docs/phase5-features-design.md} §1.2 对齐）：
 * <ul>
 *   <li>全局 {@code ADMIN}：跨项目放行；</li>
 *   <li>非项目成员：一律拒绝；</li>
 *   <li>读请求（GET/HEAD）：任意项目成员（含 VIEWER）可访问；</li>
 *   <li>写请求：VIEWER 一律拒绝；DEVELOPER 可写业务数据（用例/接口/计划/批次/组件/数据源/生成器/执行），
 *       但不能改「配置类」资源（环境、通知渠道与规则、CI 配置、成员管理、工程/版本/模块）；</li>
 *   <li>MAINTAINER / OWNER：放行全部配置类写操作。</li>
 * </ul>
 *
 * <p>注：设计稿把「成员管理 / 删除项目」列为 OWNER 专属，但现有
 * {@code ProjectMemberServiceImpl} 已允许 OWNER/MAINTAINER 共同管理成员，
 * 为避免与本拦截器冲突、破坏既有行为，此处统一按 MAINTAINER+ 处理。
 *
 * <p>额外做「对象归属校验」：对路径中带 id 的主要业务实体，反查其 {@code project_id}
 * 是否与请求头项目一致，防止「在 A 项目里操作 B 项目的数据」。无 {@code project_id}
 * 列的表（接口/模块/版本/数据源等）不参与此项，仍受角色门禁约束。
 */
@Slf4j
@Component
@RequiredArgsConstructor
public class ProjectAccessInterceptor implements HandlerInterceptor {

    /** 前端统一注入的当前项目 ID 请求头 */
    public static final String HEADER_PROJECT_ID = "X-Project-Id";

    private static final String ROLE_ADMIN = "ADMIN";

    /** 无需项目上下文即可访问的路径（登录态仍由 Spring Security 保证） */
    private static final List<String> SKIP_PREFIXES = List.of(
            "/api/auth/",              // 登录 / 注册 / 验证码 / 登出
            "/api/user/",              // 个人信息、用户列表（成员邀请下拉）
            "/api/project/list",       // 选择项目页：此时尚未选定项目
            "/api/project/my-role",    // 切换项目后查角色，本身不能先校验角色
            "/api/ci/trigger",         // CI 触发走 X-CI-Token 免 JWT
            "/api/ci/result/",         // CI 轮询结果
            "/api/ci/report/",         // CI JUnit 报告
            "/api/dashboard/stats",    // 仅旧工作台全局统计无需项目上下文；看板 5 接口须走 RBAC
            "/api/base/generator/functions",  // 生成器函数清单（静态元数据）
            "/api/base/generator/preview"     // 试生成（不落库）
    );

    /** 配置类资源：写操作至少 MAINTAINER */
    private static final List<String> CONFIG_PREFIXES = List.of(
            "/api/env",                // 环境配置（含数据库账号）
            "/api/notify/channel",     // 通知渠道
            "/api/notify/rule",        // 通知规则
            "/api/ci/config",          // CI 配置与 token
            "/api/project/member",     // 成员管理
            "/api/base/project",       // 工程（项目）设置
            "/api/base/version",       // 版本管理
            "/api/base/module"         // 模块管理
    );

    /** 所有项目成员（含 VIEWER）都可执行的写操作：不改变业务数据归属 */
    private static final List<String> MEMBER_WRITE_PREFIXES = List.of(
            "/api/notify/messages",    // 站内信标记已读
            "/api/env/test-connection" // 数据库连接探测（只读连通性）
    );

    /** 路径首段数字不是实体 id，不参与归属反查 */
    private static final List<String> NO_OWNERSHIP_PREFIXES = List.of(
            "/api/plan/batch/run/"     // run/{runId} 是批次运行 ID，不是 tb_plan_batch.id
    );

    /** 路径首段数字本身就是 projectId 的端点，必须与请求上下文一致 */
    private static final List<String> PATH_PROJECT_PREFIXES = List.of(
            "/api/ci/config/"          // /api/ci/config/{projectId}/token
    );

    /**
     * 对象归属校验：路径前缀 → 业务表（按前缀长度降序匹配，保证 /api/plan/batch 优先于 /api/plan）。
     * 仅登记「有 project_id 列且 id 为路径首段数字」的表。
     */
    private static final List<Map.Entry<String, String>> OWNERSHIP_TABLES = List.of(
            Map.entry("/api/plan/batch/", "tb_plan_batch"),
            Map.entry("/api/plan/", "tb_test_plan"),
            Map.entry("/api/case/", "tb_test_case"),
            // 调试记录：id 是 debugRunId，不是 executionId，必须查 tb_debug_run
            // （否则会拿它去 tb_execution 反查：查不到就放行=越权，撞号则误报 403）
            Map.entry("/api/execute/debug/", "tb_debug_run"),
            Map.entry("/api/execute/case/", "tb_test_case"),
            Map.entry("/api/execute/history/", "tb_test_case"),
            Map.entry("/api/execute/", "tb_execution"),
            Map.entry("/api/component/", "tb_api_component"),
            Map.entry("/api/env/", "tb_test_env"),
            Map.entry("/api/base/generator/", "tb_data_generator"),
            Map.entry("/api/base/project/", "tb_application"),
            Map.entry("/api/notify/channel/", "tb_notify_channel"),
            Map.entry("/api/notify/rule/", "tb_notify_rule")
    );

    private final ProjectMemberMapper projectMemberMapper;
    private final JdbcTemplate jdbcTemplate;

    @Override
    public boolean preHandle(HttpServletRequest request, HttpServletResponse response, Object handler) {
        String method = request.getMethod();
        if ("OPTIONS".equalsIgnoreCase(method)) {
            return true;
        }
        String path = request.getRequestURI();
        if (!path.startsWith("/api/") || isSkipped(path, method)) {
            return true;
        }

        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !(auth.getPrincipal() instanceof UserPrincipal principal)) {
            // 白名单路径（如 /api/ci/trigger）没有登录主体，交给各自鉴权机制处理
            return true;
        }
        if (ROLE_ADMIN.equals(principal.getRole())) {
            return true;
        }

        Long projectId = resolveProjectId(request);
        if (projectId == null) {
            throw new BizException(ResultCode.FORBIDDEN,
                    "缺少项目上下文，请先选择项目（请求头 " + HEADER_PROJECT_ID + "）");
        }

        // 显式 query 参数与请求头不一致时拒绝，避免「头选 A、参数传 B」
        String queryProjectId = request.getParameter("projectId");
        if (queryProjectId != null && !queryProjectId.isBlank()
                && !String.valueOf(projectId).equals(queryProjectId.trim())) {
            throw new BizException(ResultCode.FORBIDDEN, "请求的项目上下文与参数不一致");
        }

        ProjectMember member = projectMemberMapper.selectByProjectAndUser(projectId, principal.getId());
        if (member == null || (member.getDeleted() != null && member.getDeleted() != 0)) {
            throw new BizException(ResultCode.FORBIDDEN, "您不是该项目成员，无权访问");
        }
        ProjectRole role = ProjectRole.from(member.getRole());
        if (role == null) {
            throw new BizException(ResultCode.FORBIDDEN, "项目角色配置异常：" + member.getRole());
        }

        boolean readOnly = "GET".equalsIgnoreCase(method) || "HEAD".equalsIgnoreCase(method);
        if (readOnly) {
            // 读权限：任意项目成员；同时仍校验被访问对象的归属
            verifyOwnership(path, projectId);
            return true;
        }

        ProjectRole required = requiredWriteRole(path);
        if (!role.isAtLeast(required)) {
            throw new BizException(ResultCode.FORBIDDEN,
                    "当前项目角色 " + role + " 无权执行该操作，至少需要 " + required);
        }
        verifyOwnership(path, projectId);
        return true;
    }

    /**
     * 是否跳过项目门禁。抽成静态方法供 {@link com.atp.config.ProjectBodyGuardAdvice} 复用，
     * 保证「拦截器」与「请求体 projectId 校验」使用同一份白名单，避免两处规则漂移。
     */
    public static boolean isSkipped(String path, String method) {
        if (!path.startsWith("/api/") || matchesAny(path, SKIP_PREFIXES)) {
            return true;
        }
        // 新建项目是全局动作：此时用户可能还没选过任何项目，或当前项目角色只是 VIEWER，
        // 不能用「旧项目」的角色去限制创建新项目（创建后自动成为该项目的 OWNER）。
        return "POST".equalsIgnoreCase(method)
                && ("/api/project".equals(path) || "/api/project/".equals(path));
    }

    /** 解析项目上下文：优先请求头，其次 query 参数 */
    private Long resolveProjectId(HttpServletRequest request) {
        String raw = request.getHeader(HEADER_PROJECT_ID);
        if (raw == null || raw.isBlank()) {
            raw = request.getParameter("projectId");
        }
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return Long.valueOf(raw.trim());
        } catch (NumberFormatException e) {
            throw new BizException(ResultCode.BAD_REQUEST, "非法的项目 ID：" + raw);
        }
    }

    /** 写操作所需最低角色 */
    private ProjectRole requiredWriteRole(String path) {
        if (matchesAny(path, MEMBER_WRITE_PREFIXES)) {
            return ProjectRole.VIEWER;
        }
        if (matchesAny(path, CONFIG_PREFIXES)) {
            return ProjectRole.MAINTAINER;
        }
        // 默认：业务数据写操作（用例 / 接口 / 计划 / 批次 / 组件 / 数据源 / 生成器 / 执行）
        return ProjectRole.DEVELOPER;
    }

    /**
     * 校验路径 id 指向的实体确实属于当前项目。
     * 查不到记录时放行，由业务层返回「资源不存在」，避免把 404 变成 403。
     */
    private void verifyOwnership(String path, Long projectId) {
        // 路径里直接带 projectId 的端点（如 CI token 重置），优先按上下文比对
        String pathProjectPrefix = PATH_PROJECT_PREFIXES.stream()
                .filter(path::startsWith).findFirst().orElse(null);
        if (pathProjectPrefix != null) {
            String pid = firstNumericSegment(path.substring(pathProjectPrefix.length()));
            if (pid != null && !String.valueOf(projectId).equals(pid)) {
                throw new BizException(ResultCode.FORBIDDEN, "路径中的项目 ID 与当前项目上下文不一致");
            }
            return;
        }
        if (matchesAny(path, NO_OWNERSHIP_PREFIXES)) {
            return;
        }
        Map.Entry<String, String> rule = OWNERSHIP_TABLES.stream()
                .filter(e -> path.startsWith(e.getKey()))
                .max(Comparator.comparingInt(e -> e.getKey().length()))
                .orElse(null);
        if (rule == null) {
            return;
        }
        String table = rule.getValue();
        String id = firstNumericSegment(path.substring(rule.getKey().length()));
        if (id == null) {
            return;
        }
        try {
            // 表名来自本类常量映射，非用户输入，不存在 SQL 注入
            List<Map<String, Object>> rows = jdbcTemplate.queryForList(
                    "SELECT project_id FROM " + table + " WHERE id = ? LIMIT 1", id);
            if (rows.isEmpty() || rows.get(0).get("project_id") == null) {
                return;
            }
            Object owner = rows.get(0).get("project_id");
            if (!String.valueOf(projectId).equals(String.valueOf(owner))) {
                throw new BizException(ResultCode.FORBIDDEN, "该资源不属于当前项目，无权操作");
            }
        } catch (BizException e) {
            throw e;
        } catch (Exception e) {
            // 归属查询失败不应让整个请求 500：记录日志后仅保留角色门禁
            log.warn("项目归属校验跳过：table={} path={} cause={}", table, path, e.getMessage());
        }
    }

    /** 返回路径中第一段纯数字（如 /api/plan/batch/45/execute → 45） */
    private String firstNumericSegment(String tail) {
        for (String seg : tail.split("/")) {
            if (seg.matches("\\d+")) {
                return seg;
            }
        }
        return null;
    }

    private static boolean matchesAny(String path, List<String> prefixes) {
        return prefixes.stream().anyMatch(path::startsWith);
    }
}
