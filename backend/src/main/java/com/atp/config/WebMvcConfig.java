package com.atp.config;

import com.atp.security.ProjectAccessInterceptor;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

/**
 * Web MVC 配置：注册项目级 RBAC 门禁拦截器。
 *
 * <p>拦截所有 {@code /api/**} 请求；无需项目上下文的路径白名单由
 * {@link ProjectAccessInterceptor} 内部维护，便于与权限规则一并查阅。
 */
@Configuration
@RequiredArgsConstructor
public class WebMvcConfig implements WebMvcConfigurer {

    private final ProjectAccessInterceptor projectAccessInterceptor;

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(projectAccessInterceptor)
                .addPathPatterns("/api/**")
                .order(1);
    }
}
