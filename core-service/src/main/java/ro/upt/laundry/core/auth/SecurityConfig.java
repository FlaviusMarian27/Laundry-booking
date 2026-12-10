package ro.upt.laundry.core.auth;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.crypto.password.Pbkdf2PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.csrf.HttpSessionCsrfTokenRepository;
import org.springframework.security.web.util.matcher.RequestMatcher;

import java.io.IOException;

import static org.springframework.security.config.Customizer.withDefaults;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {
    // The existing MCP sender has no credentials or browser session. Keep its narrow ingress contract.
    private static final RequestMatcher LEGACY_PROPOSAL_REQUEST = request ->
            "POST".equals(request.getMethod()) && "/proposals".equals(request.getServletPath())
                    && request.getHeader("Cookie") == null && request.getHeader("Authorization") == null
                    && request.getHeader("Origin") == null && request.getHeader("Referer") == null
                    && request.getHeader("Sec-Fetch-Site") == null;

    @Bean
    PasswordEncoder passwords() {
        return Pbkdf2PasswordEncoder.defaultsForSpringSecurity_v5_8();
    }

    @Bean
    HttpSessionSecurityContextRepository sessionContexts() {
        return new HttpSessionSecurityContextRepository();
    }

    @Bean
    HttpSessionCsrfTokenRepository csrfTokens() {
        return new HttpSessionCsrfTokenRepository();
    }

    @Bean
    SecurityFilterChain security(HttpSecurity http, HttpSessionSecurityContextRepository sessions,
                                 HttpSessionCsrfTokenRepository csrfTokens, Environment environment) throws Exception {
        boolean local = environment.acceptsProfiles(Profiles.of("local"));
        RequestMatcher proposalIngress = request -> local && LEGACY_PROPOSAL_REQUEST.matches(request);
        return http
                .cors(withDefaults())
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens).ignoringRequestMatchers(proposalIngress))
                .securityContext(context -> context.securityContextRepository(sessions))
                .requestCache(cache -> cache.disable())
                .exceptionHandling(errors -> errors
                        .authenticationEntryPoint((request, response, error) ->
                                problem(response, 401, "Sesiunea a expirat sau trebuie să te autentifici."))
                        .accessDeniedHandler((request, response, error) ->
                                problem(response, 403, "Nu ai permisiunea necesară sau sesiunea trebuie reîmprospătată.")))
                .logout(logout -> logout.logoutUrl("/auth/logout").deleteCookies("JSESSIONID")
                        .logoutSuccessHandler((request, response, authentication) -> response.setStatus(204)))
                .authorizeHttpRequests(routes -> routes
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/auth/csrf", "/machines", "/swagger-ui.html",
                                "/swagger-ui/**", "/v3/api-docs/**", "/v3/api-docs.yaml").permitAll()
                        .requestMatchers(HttpMethod.POST, "/auth/register", "/auth/login").permitAll()
                        .requestMatchers("/auth/profile").hasRole("STUDENT")
                        .requestMatchers(proposalIngress).permitAll()
                        .requestMatchers(HttpMethod.POST, "/proposals", "/proposals/**",
                                "/machines/*/maintenance/close").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/proposals", "/proposals/**", "/faults", "/feedback").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.GET, "/machines/*/bookings").hasRole("ADMIN")
                        .requestMatchers(HttpMethod.POST, "/bookings", "/bookings/*/start", "/faults", "/feedback")
                                .hasRole("STUDENT")
                        .requestMatchers("/auth/session", "/machines/*/availability", "/bookings", "/bookings/*",
                                "/bookings/*/cancel").hasAnyRole("STUDENT", "ADMIN")
                        .anyRequest().denyAll())
                .build();
    }

    private static void problem(HttpServletResponse response, int status, String detail) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json;charset=UTF-8");
        response.getWriter().write("{\"status\":" + status + ",\"detail\":\"" + detail + "\"}");
    }
}
