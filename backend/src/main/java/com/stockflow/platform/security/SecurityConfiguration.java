package com.stockflow.platform.security;

import org.springframework.boot.actuate.endpoint.web.WebServerNamespace;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Configuration;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.http.HttpMethod;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.security.web.savedrequest.NullRequestCache;
import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.csrf.CsrfTokenRequestAttributeHandler;
import org.springframework.web.context.support.WebApplicationContextUtils;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;
import java.util.List;

@Configuration
public class SecurityConfiguration {
    private final boolean jwtEnabled;
    private final List<String> allowedOrigins;
    private final int maximumRequestBodyBytes;

    @org.springframework.beans.factory.annotation.Autowired
    public SecurityConfiguration(@Value("${stockflow.auth.jwt.enabled:false}") String jwtEnabled,
                                 @Value("${stockflow.auth.allowed-origins:}") List<String> allowedOrigins,
                                 @Value("${stockflow.security.max-request-body-bytes:1048576}") int maximumRequestBodyBytes) {
        if (!"true".equalsIgnoreCase(jwtEnabled) && !"false".equalsIgnoreCase(jwtEnabled)) {
            throw new IllegalArgumentException("stockflow.auth.jwt.enabled must be true or false.");
        }
        this.jwtEnabled = Boolean.parseBoolean(jwtEnabled);
        if (allowedOrigins.contains("*") || allowedOrigins.contains("null")) throw new IllegalArgumentException("Browser origins must be explicit.");
        this.allowedOrigins=List.copyOf(allowedOrigins);
        this.maximumRequestBodyBytes = maximumRequestBodyBytes;
    }

    public SecurityConfiguration(String jwtEnabled, List<String> allowedOrigins) {
        this(jwtEnabled, allowedOrigins, 1_048_576);
    }

    @Bean
    org.springframework.web.cors.CorsConfigurationSource corsConfigurationSource() {
        CorsConfiguration cors=new CorsConfiguration();
        cors.setAllowedOrigins(allowedOrigins);
        cors.setAllowedMethods(List.of("GET","POST","PUT","DELETE","OPTIONS"));
        cors.setAllowedHeaders(List.of("Content-Type","X-XSRF-TOKEN","Authorization","API-Version",
                "X-StockFlow-User-Activity"));
        cors.setAllowCredentials(true);
        cors.setMaxAge(600L);
        UrlBasedCorsConfigurationSource source=new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**",cors);
        return source;
    }

    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @Bean
    SecurityFilterChain applicationSecurity(HttpSecurity http, ObjectProvider<JwtDecoder> decoders,
                                           ObjectProvider<com.stockflow.auth.AuthenticationSessionService> sessionProvider) throws Exception {
        if (jwtEnabled) {
            JwtDecoder decoder = decoders.getObject();
            http.oauth2ResourceServer(resource -> resource.jwt(jwt -> jwt.decoder(decoder)));
        }
        CookieCsrfTokenRepository csrfTokens = CookieCsrfTokenRepository.withHttpOnlyFalse();
        csrfTokens.setCookieCustomizer(cookie -> cookie.path("/").secure(true).sameSite("Strict"));
        // The resource-server CSRF exemption also matches bearer-authenticated auth/account operations.
        // Reapply CSRF there; the standard filter still exempts explicitly bearer-authenticated business APIs.
        CsrfFilter authenticationCsrf = new CsrfFilter(csrfTokens);
        authenticationCsrf.setRequireCsrfProtectionMatcher(SecurityConfiguration::requiresAuthenticationCsrf);
        authenticationCsrf.setRequestHandler(new CsrfTokenRequestAttributeHandler());
        authenticationCsrf.setAccessDeniedHandler((request, response, exception) -> writeProblem(response,
                HttpServletResponse.SC_FORBIDDEN, "Forbidden", "Access is denied."));
        http.cors(cors -> {})
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.requestCache(new NullRequestCache()))
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens)
                        .csrfTokenRequestHandler(new CsrfTokenRequestAttributeHandler())
                        .requireCsrfProtectionMatcher(SecurityConfiguration::requiresCsrfProtection))
                .addFilterBefore(new JsonRequestBodyLimitFilter(maximumRequestBodyBytes),
                        org.springframework.security.web.csrf.CsrfFilter.class)
                .addFilterBefore(authenticationCsrf, CsrfFilter.class)
                .headers(headers -> headers
                        .contentTypeOptions(options -> {})
                        .frameOptions(frame -> frame.deny())
                        .referrerPolicy(policy -> policy.policy(ReferrerPolicyHeaderWriter.ReferrerPolicy.STRICT_ORIGIN_WHEN_CROSS_ORIGIN))
                        .httpStrictTransportSecurity(hsts -> hsts.includeSubDomains(true).maxAgeInSeconds(31536000)))
                .logout(AbstractHttpConfigurer::disable)
                .authorizeHttpRequests(authorize -> authorize
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/health", "/api/auth/csrf").permitAll()
                        .requestMatchers(SecurityConfiguration::isManagementHealth).permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/auth/login", "/api/auth/refresh",
                                "/api/auth/activation/requests", "/api/auth/activation",
                                "/api/auth/password-reset/requests", "/api/auth/forgot-password",
                                "/api/auth/password-reset", "/api/auth/email-change").permitAll()
                        .requestMatchers("/api/auth/**", "/api/employees/**", "/api/categories/**", "/api/units/**", "/api/products/**", "/api/suppliers/**", "/api/supplier-offers/**", "/api/warehouses/**", "/api/product-warehouse-mappings/**", "/api/inventory/**", "/api/purchase-orders/**", "/api/goods-receipts/**", "/api/customers/**", "/api/sales-orders/**", "/api/warehouse-transfers/**", "/api/dashboard/**", "/api/alerts/**", "/api/reports/**", "/api/audit/**", "/api/settings/**").authenticated()
                        .anyRequest().denyAll())
                .exceptionHandling(exceptions -> exceptions.authenticationEntryPoint(
                        (request, response, exception) -> writeProblem(response,
                                HttpServletResponse.SC_UNAUTHORIZED, "Unauthorized", "Authentication is required."))
                        .accessDeniedHandler((request, response, exception) -> writeProblem(response,
                                HttpServletResponse.SC_FORBIDDEN, "Forbidden", "Access is denied.")));
        com.stockflow.auth.AuthenticationSessionService sessions = sessionProvider.getIfAvailable();
        if (sessions != null) {
            http.addFilterAfter(new com.stockflow.auth.SessionActivityFilter(sessions),
                    org.springframework.security.web.access.intercept.AuthorizationFilter.class);
        }
        return http.build();
    }

    private static boolean isManagementHealth(HttpServletRequest request) {
        // Boot shares this filter chain with the separate management servlet context.
        return HttpMethod.GET.matches(request.getMethod()) && "/actuator/health".equals(request.getRequestURI())
                && WebServerNamespace.MANAGEMENT.equals(WebServerNamespace.from(
                        WebApplicationContextUtils.getRequiredWebApplicationContext(request.getServletContext())));
    }

    private static boolean requiresCsrfProtection(HttpServletRequest request) {
        String method = request.getMethod();
        if ("GET".equals(method) || "HEAD".equals(method) || "TRACE".equals(method) || "OPTIONS".equals(method)) {
            return false;
        }
        String path = request.getServletPath();
        boolean authenticationOrEmployeeRoute = path.equals("/api/auth") || path.startsWith("/api/auth/")
                || path.equals("/api/employees") || path.startsWith("/api/employees/");
        if (authenticationOrEmployeeRoute) return true;

        String authorization = request.getHeader("Authorization");
        return authorization == null || !authorization.regionMatches(true, 0, "Bearer ", 0, 7)
                || authorization.substring(7).isBlank();
    }

    private static boolean requiresAuthenticationCsrf(HttpServletRequest request) {
        String method = request.getMethod();
        if ("GET".equals(method) || "HEAD".equals(method) || "TRACE".equals(method) || "OPTIONS".equals(method)) {
            return false;
        }
        String path = request.getServletPath();
        return path.equals("/api/auth") || path.startsWith("/api/auth/")
                || path.equals("/api/employees") || path.startsWith("/api/employees/");
    }

    private static void writeProblem(HttpServletResponse response, int status, String title, String detail)
            throws java.io.IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.setHeader("Cache-Control", "no-store");
        response.setHeader("Pragma", "no-cache");
        response.getWriter().write("{\"type\":\"about:blank\",\"title\":\"" + title
                + "\",\"status\":" + status + ",\"detail\":\"" + detail + "\"}");
    }
}
