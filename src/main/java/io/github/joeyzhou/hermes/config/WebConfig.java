package io.github.joeyzhou.hermes.config;

import cn.dev33.satoken.interceptor.SaInterceptor;
import cn.dev33.satoken.router.SaRouter;
import cn.dev33.satoken.stp.StpUtil;
import java.util.concurrent.Executors;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.task.AsyncTaskExecutor;
import org.springframework.core.task.support.TaskExecutorAdapter;
import org.springframework.web.servlet.config.annotation.AsyncSupportConfigurer;
import org.springframework.web.servlet.config.annotation.CorsRegistry;
import org.springframework.web.servlet.config.annotation.InterceptorRegistry;
import org.springframework.web.servlet.config.annotation.ViewControllerRegistry;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

@Configuration
public class WebConfig implements WebMvcConfigurer {

    @Bean(name = "virtualThreadExecutor")
    public AsyncTaskExecutor virtualThreadExecutor() {
        // I/O 密集型 SSE 与上游模型流式透传统一交由 JDK 25 虚拟线程执行，避免占满平台线程池。
        return new TaskExecutorAdapter(Executors.newVirtualThreadPerTaskExecutor());
    }

    @Override
    public void configureAsyncSupport(AsyncSupportConfigurer configurer) {
        configurer.setTaskExecutor(virtualThreadExecutor());
        configurer.setDefaultTimeout(120_000L);
    }

    @Override
    public void addCorsMappings(CorsRegistry registry) {
        registry.addMapping("/api/**")
                .allowedOriginPatterns("*")
                .allowedMethods("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS")
                .allowedHeaders("*")
                .allowCredentials(true);
    }

    @Override
    public void addInterceptors(InterceptorRegistry registry) {
        registry.addInterceptor(new SaInterceptor(handle ->
                SaRouter.match("/api/**")
                        .notMatch(
                                "/api/auth/login",
                                "/api/auth/demo-accounts",
                                "/api/im/feishu/**",
                                "/api/im/wecom/**"
                        )
                        .check(r -> StpUtil.checkLogin())
        )).addPathPatterns("/api/**");
    }

    @Override
    public void addViewControllers(ViewControllerRegistry registry) {
        registry.addViewController("/profiles").setViewName("forward:/index.html");
        registry.addViewController("/memory-routes").setViewName("forward:/index.html");
        registry.addViewController("/catalog").setViewName("forward:/index.html");
        registry.addViewController("/budgets").setViewName("forward:/index.html");
        registry.addViewController("/workspace").setViewName("forward:/index.html");
        registry.addViewController("/approvals").setViewName("forward:/index.html");
        registry.addViewController("/audit").setViewName("forward:/index.html");
        registry.addViewController("/login").setViewName("forward:/index.html");
    }
}
