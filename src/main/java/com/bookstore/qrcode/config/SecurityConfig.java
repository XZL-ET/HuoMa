package com.bookstore.qrcode.config;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Spring Security 安全配置。
 * <p>
 * 采用表单登录 + BCrypt 密码编码，保护所有管理后台页面，
 * 同时保持企微回调接口和健康检查端点公开访问。
 * </p>
 */
@Configuration
@EnableWebSecurity
public class SecurityConfig {

    @Autowired
    @Qualifier("rateLimitRedisTemplate")
    private StringRedisTemplate rateLimitRedisTemplate;

    @Autowired
    private LoginSuccessHandler loginSuccessHandler;

    @Value("${app.school-rate-limit.max-per-minute:30}")
    private int schoolRateLimitMaxPerMinute;

    @Bean
    public SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        http
                .csrf(csrf -> csrf
                        // 企微回调 POST 无 CSRF token，必须跳过 CSRF 校验
                        .ignoringRequestMatchers("/api/wecom/callback/**")
                        // H5 收集表单提交无 CSRF token
                        .ignoringRequestMatchers("/api/form/submit")
                        // 家长文书提交无 CSRF token
                        .ignoringRequestMatchers("/api/doc/submit")
                        // 补发表单提交无 CSRF token
                        .ignoringRequestMatchers("/api/form/resend-submit")
                        // 管理后台内部 API（活码操作 / 在职继承等），页面内 fetch() 调用无 CSRF token
                        .ignoringRequestMatchers("/api/qrcodes/**")
                        .ignoringRequestMatchers("/api/inheritance/**")
                        .ignoringRequestMatchers("/qrcodes/*/transfer/**")
                        .ignoringRequestMatchers("/qrcodes/*/agents/batch-recycle")
                        // 客户标签修复：管理后台表单提交
                        .ignoringRequestMatchers("/customers/repair-tags")
                        // 年级封面图上传/删除：管理后台页面内 fetch() 调用无 CSRF token
                        .ignoringRequestMatchers("/admin/form-templates/grade-cover")
                        .ignoringRequestMatchers("/admin/form-templates/grade-cover/delete")
                        // 企微标签同步：部署后一键触发
                        .ignoringRequestMatchers("/admin/tags/sync")
                        // 备注修复：部署后一键触发
                        .ignoringRequestMatchers("/admin/repair-remarks")
                        .ignoringRequestMatchers("/admin/dlq/replay"))
                .authorizeHttpRequests(authz -> authz
                        // 企微回调：URL 验证 + 事件推送，必须公开
                        .requestMatchers("/api/wecom/callback/**").permitAll()
                        // Actuator 健康检查：供 K8s 探针使用
                        .requestMatchers("/actuator/health/**").permitAll()
                        .requestMatchers("/actuator/metrics/**").hasRole("ADMIN")
                        // H5 收集表单：客户侧无需登录（含县区码选校/年级接口、补发表单提交）
                        .requestMatchers("/form/**", "/api/form/submit",
                                "/api/form/schools", "/api/form/grades",
                                "/api/form/resend-submit").permitAll()
                        // 家长端文书填写页/成稿页与学校信息接口：凭签名或不可猜令牌访问，无需登录
                        .requestMatchers("/doc/**", "/api/doc/**").permitAll()
                        // 下载中心全部路径：由 DownloadAuthenticationFilter 独立处理认证
                        .requestMatchers("/download/**").permitAll()
                        // 用户管理：仅 admin 可访问
                        .requestMatchers("/users/**").hasRole("ADMIN")
                        // 转接记录查看：仅 admin 可访问
                        .requestMatchers("/transfers/**").hasRole("ADMIN")
                        // 区县负责人配置：仅 admin 可访问
                        .requestMatchers("/admin/district-managers/**").hasRole("ADMIN")
                        // 地区欢迎语配置：仅 admin 可访问
                        .requestMatchers("/admin/region-welcome/**").hasRole("ADMIN")
                        // 文书模板后台：仅 admin 可访问
                        .requestMatchers("/admin/doc-templates/**").hasRole("ADMIN")
                        // 地区文书配置与学校监督电话：仅 admin 可访问
                        .requestMatchers("/admin/doc-regions/**").hasRole("ADMIN")
                        // 文书统计与导出/作废：仅 admin 可访问
                        .requestMatchers("/admin/doc-stats/**").hasRole("ADMIN")
                        // 学校自助查询：公开页面（由 SchoolRateLimitFilter 提供频控）
                        .requestMatchers("/s/**").permitAll()
                        // 学校管理后台：仅 admin 可访问
                        .requestMatchers("/admin/schools/**").hasRole("ADMIN")
                        // 表单模板管理：仅 admin 可访问
                        .requestMatchers("/admin/form-templates/**").hasRole("ADMIN")
                        // 学校分类管理：仅 admin 可访问
                        .requestMatchers("/admin/categories/**").hasRole("ADMIN")
                        // 企微标签同步：仅 admin 可访问
                        .requestMatchers("/admin/tags/sync").hasRole("ADMIN")
                        // 备注修复：仅 admin 可访问
                        .requestMatchers("/admin/repair-remarks").hasRole("ADMIN")
                        // DLQ 重放：仅 admin 可访问
                        .requestMatchers("/admin/dlq/replay").hasRole("ADMIN")
                        // 系统配置管理：仅 admin 可访问
                        .requestMatchers("/admin/system-config/**").hasRole("ADMIN")
                        // 年级标签归并：仅 admin 可访问（含删除企微标签等破坏性操作）
                        .requestMatchers("/admin/tag-migration/**").hasRole("ADMIN")
                        // 学校入口二维码管理：仅 admin 可访问
                        .requestMatchers("/admin/school-entry/**").hasRole("ADMIN")
                        // 严格同部门清退：仅 admin 可访问（破坏性操作，含开关与确认执行）
                        .requestMatchers("/strict-dept/**").hasRole("ADMIN")
                        // 登录页面及静态资源（含上传的卡片图片，企微服务器需匿名抓取）
                        // /vendor/** 为本地打包的前端库，登录页与客户侧公开页也需匿名加载
                        .requestMatchers("/login", "/css/**", "/js/**", "/vendor/**", "/uploads/**").permitAll()
                        // 运维端点：仅 admin（health 详情含 Stream/PEL 深度，dlq 重放为破坏性操作）
                        .requestMatchers("/api/health/**").hasRole("ADMIN")
                        // 自动在职继承全局开关：仅 admin（破坏性，影响全局继承行为）
                        .requestMatchers("/api/inheritance/**").hasRole("ADMIN")
                        // 其余所有请求需要登录
                        .anyRequest().authenticated()
                )
                .formLogin(form -> form
                        .loginPage("/login")
                        .failureUrl("/login?error")
                        .successHandler(loginSuccessHandler)
                        .permitAll()
                )
                .logout(logout -> logout
                        .logoutUrl("/logout")
                        .logoutSuccessUrl("/login?logout")
                        .invalidateHttpSession(true)
                        .deleteCookies("JSESSIONID")
                        .permitAll()
                )
                .addFilterBefore(schoolRateLimitFilter(),
                        org.springframework.security.web.access.intercept.AuthorizationFilter.class);
        return http.build();
    }

    @Bean
    public SchoolRateLimitFilter schoolRateLimitFilter() {
        return new SchoolRateLimitFilter(rateLimitRedisTemplate, schoolRateLimitMaxPerMinute);
    }

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }
}
