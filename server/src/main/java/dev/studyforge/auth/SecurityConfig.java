package dev.studyforge.auth;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import dev.studyforge.ApiError;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Locale;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
@RequiredArgsConstructor
class SecurityConfig {
    private final ObjectMapper json;

    @Bean
    PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    @Bean
    UserDetailsService userDetailsService(UserMapper users) {
        return username -> {
            AppUser user =
                    users.selectOne(
                            Wrappers.<AppUser>lambdaQuery()
                                    .eq(AppUser::getLoginName, username.toLowerCase(Locale.ROOT)));
            if (user == null) throw new UsernameNotFoundException("账号不存在");
            return new Account(user);
        };
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http) throws Exception {
        return http.authorizeHttpRequests(
                        auth ->
                                auth.requestMatchers(
                                                HttpMethod.GET,
                                                "/api/v1/auth/session",
                                                "/ops/prometheus",
                                                "/health",
                                                "/ready")
                                        .permitAll()
                                        .requestMatchers(
                                                HttpMethod.POST,
                                                "/api/v1/auth/register",
                                                "/api/v1/auth/login")
                                        .permitAll()
                                        .requestMatchers("/error")
                                        .permitAll()
                                        .anyRequest()
                                        .authenticated())
                .requestCache(cache -> cache.disable())
                .formLogin(
                        login ->
                                login.loginProcessingUrl("/api/v1/auth/login")
                                        .successHandler((req, res, auth) -> res.setStatus(204))
                                        .failureHandler(
                                                (req, res, ex) -> error(res, 401, "用户名或密码错误")))
                .logout(
                        logout ->
                                logout.logoutUrl("/api/v1/auth/logout")
                                        .logoutSuccessHandler(
                                                (req, res, auth) -> res.setStatus(204)))
                .exceptionHandling(
                        handler ->
                                handler.authenticationEntryPoint(
                                                (req, res, ex) -> error(res, 401, "请先登录"))
                                        .accessDeniedHandler(
                                                (req, res, ex) -> error(res, 403, "请求已失效，请刷新页面")))
                .build();
    }

    private void error(HttpServletResponse response, int status, String message)
            throws IOException {
        response.setStatus(status);
        response.setContentType("application/json;charset=UTF-8");
        json.writeValue(response.getWriter(), ApiError.of(status, message));
    }
}
