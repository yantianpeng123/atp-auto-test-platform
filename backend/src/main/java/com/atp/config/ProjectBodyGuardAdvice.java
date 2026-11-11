package com.atp.config;

import com.atp.common.exception.BizException;
import com.atp.common.result.ResultCode;
import com.atp.security.ProjectAccessInterceptor;
import com.atp.security.UserPrincipal;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import lombok.RequiredArgsConstructor;
import org.springframework.core.MethodParameter;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpInputMessage;
import org.springframework.http.MediaType;
import org.springframework.http.converter.HttpMessageConverter;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.context.request.RequestAttributes;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.servlet.mvc.method.annotation.RequestBodyAdvice;

import jakarta.servlet.http.HttpServletRequest;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.SequenceInputStream;
import java.lang.reflect.Type;

/**
 * 请求体项目归属校验（配合 {@link ProjectAccessInterceptor} 的「服务端唯一一把锁」）。
 *
 * <p>拦截器只能看到请求头与 query 参数，无法覆盖 {@code @RequestBody} 里的 {@code projectId}：
 * 若只校验请求头，攻击者把头设为自己有权限的项目 A、body 里写项目 B，仍可跨项目写入数据。
 * 本 Advice 在 Spring 解析 {@code @RequestBody} 之前读取 JSON，比对顶层 {@code projectId}
 * 与当前项目上下文，不一致直接拒绝。
 *
 * <p>实现要点：
 * <ul>
 *   <li>读过输入流后<b>必须</b>返回可重放的 {@link HttpInputMessage}，否则 Controller 会拿到空 body；
 *       超过 {@value #MAX_INSPECT_BYTES} 字节的请求用 {@link SequenceInputStream} 拼回流，
 *       不整包缓存，避免大请求占用内存；</li>
 *   <li>只处理 JSON 且非白名单路径；文件上传（MultipartFile）不走 {@code @RequestBody}，不受影响；</li>
 *   <li>全局 ADMIN 跨项目放行；白名单路径与 {@link ProjectAccessInterceptor#isSkipped} 共用一份规则。</li>
 * </ul>
 */
@ControllerAdvice
@RequiredArgsConstructor
public class ProjectBodyGuardAdvice implements RequestBodyAdvice {

    /** 超过该大小的 JSON 不做解析校验（仍保证可重放），防止超大请求被整包读进内存 */
    private static final int MAX_INSPECT_BYTES = 1024 * 1024;

    private static final String ROLE_ADMIN = "ADMIN";

    private final ObjectMapper objectMapper;

    @Override
    public boolean supports(MethodParameter methodParameter, Type targetType,
                            Class<? extends HttpMessageConverter<?>> converterType) {
        // 具体是否校验在 beforeBodyRead 里按 Content-Type / 路径判断
        return true;
    }

    @Override
    public HttpInputMessage beforeBodyRead(HttpInputMessage inputMessage, MethodParameter parameter,
                                           Type targetType,
                                           Class<? extends HttpMessageConverter<?>> converterType)
            throws IOException {
        RequestAttributes attrs = RequestContextHolder.getRequestAttributes();
        if (!(attrs instanceof ServletRequestAttributes servletAttrs)) {
            return inputMessage;
        }
        HttpServletRequest request = servletAttrs.getRequest();
        if (ProjectAccessInterceptor.isSkipped(request.getRequestURI(), request.getMethod())) {
            return inputMessage;
        }
        MediaType contentType = inputMessage.getHeaders().getContentType();
        if (contentType == null || !("json".equals(contentType.getSubtype())
                || contentType.getSubtype().endsWith("+json"))) {
            return inputMessage;
        }
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof UserPrincipal principal
                && ROLE_ADMIN.equals(principal.getRole())) {
            return inputMessage;
        }

        String context = request.getHeader(ProjectAccessInterceptor.HEADER_PROJECT_ID);
        if (!StringUtils.hasText(context)) {
            context = request.getParameter("projectId");
        }
        if (!StringUtils.hasText(context)) {
            // 缺少上下文由拦截器统一拒绝，这里不做额外判断
            return inputMessage;
        }

        byte[] head = inputMessage.getBody().readNBytes(MAX_INSPECT_BYTES + 1);
        boolean oversized = head.length > MAX_INSPECT_BYTES;
        InputStream replay = oversized
                ? new SequenceInputStream(new ByteArrayInputStream(head), inputMessage.getBody())
                : new ByteArrayInputStream(head);

        if (!oversized && head.length > 0) {
            verifyProjectId(head, context.trim());
        }
        return new ReplayableInputMessage(replay, inputMessage.getHeaders());
    }

    /** 比对 JSON 顶层 projectId；非法 JSON 交给后续 @RequestBody 解析去报错 */
    private void verifyProjectId(byte[] body, String context) {
        JsonNode node;
        try {
            node = objectMapper.readTree(body);
        } catch (IOException e) {
            return;
        }
        if (node == null || !node.isObject()) {
            return;
        }
        JsonNode pid = node.get("projectId");
        if (pid == null || pid.isNull()) {
            return;
        }
        String bodyProjectId = pid.asText().trim();
        if (!bodyProjectId.isEmpty() && !context.equals(bodyProjectId)) {
            throw new BizException(ResultCode.FORBIDDEN,
                    "请求体中的项目 ID 与当前项目上下文不一致，无权跨项目操作");
        }
    }

    @Override
    public Object afterBodyRead(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }

    @Override
    public Object handleEmptyBody(Object body, HttpInputMessage inputMessage, MethodParameter parameter,
                                  Type targetType, Class<? extends HttpMessageConverter<?>> converterType) {
        return body;
    }

    /** 读过一次后仍可向 Controller 提供同一份 body */
    private record ReplayableInputMessage(InputStream body, HttpHeaders headers) implements HttpInputMessage {
        @Override
        public InputStream getBody() {
            return body;
        }

        @Override
        public HttpHeaders getHeaders() {
            return headers;
        }
    }
}
