package com.enterprise.copilot.security;

import jakarta.servlet.DispatcherType;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.actuate.autoconfigure.security.servlet.EndpointRequest;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.provisioning.InMemoryUserDetailsManager;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.authentication.LoginUrlAuthenticationEntryPoint;
import org.springframework.security.web.servlet.util.matcher.MvcRequestMatcher;
import org.springframework.security.web.util.matcher.AnyRequestMatcher;
import org.springframework.security.web.util.matcher.OrRequestMatcher;
import org.springframework.web.servlet.handler.HandlerMappingIntrospector;

@Configuration(proxyBeanMethods = false)
@EnableWebSecurity
public class SpringSecurityConfig {

    private static final String CUSTOMER = "CUSTOMER";
    private static final String SUPPORT = "SUPPORT";

    @Bean
    @Order(1)
    SecurityFilterChain langGraphCallbacks(HttpSecurity http) throws Exception {
        return http
                .securityMatcher("/api/internal/**")
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(AbstractHttpConfigurer::disable)
                // These two callbacks authenticate a service Bearer token in InternalBizController.
                .csrf(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(HttpMethod.GET, "/api/internal/orders").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/internal/tickets").permitAll()
                        .anyRequest().denyAll())
                .build();
    }

    @Bean
    @Order(2)
    SecurityFilterChain workbench(HttpSecurity http, HandlerMappingIntrospector mvc) throws Exception {
        var paths = new MvcRequestMatcher.Builder(mvc);
        var apiOrActuator = new OrRequestMatcher(paths.pattern("/api/**"), paths.pattern("/actuator/**"),
                EndpointRequest.toAnyEndpoint());
        return http
                .requestCache(AbstractHttpConfigurer::disable)
                .exceptionHandling(exceptions -> exceptions
                        .defaultAuthenticationEntryPointFor(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED), apiOrActuator)
                        .defaultAuthenticationEntryPointFor(new LoginUrlAuthenticationEntryPoint("/login"),
                                AnyRequestMatcher.INSTANCE))
                .authorizeHttpRequests(requests -> requests
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/auth/csrf", "/api/health/check", "/actuator/health")
                        .permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/metrics", "/actuator/metrics/**",
                                "/actuator/prometheus").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.GET, "/api/metrics/summary").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.GET, "/api/admin/audit/reports/daily").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.POST, "/api/knowledge/reload").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.GET, "/api/tickets/pending").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.POST, "/api/tickets/{ticketNo}/review").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.GET, "/api/notifications").hasRole(CUSTOMER)
                        .requestMatchers(HttpMethod.GET, "/api/feedback/badcases", "/api/feedback/badcases/**")
                        .hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.POST, "/api/feedback/badcases/{turnId}/triage").hasRole(SUPPORT)
                        .requestMatchers(HttpMethod.POST, "/api/feedback/{turnId}").hasRole(CUSTOMER)
                        .requestMatchers(HttpMethod.GET, "/api/auth/session", "/api/knowledge/search")
                        .hasAnyRole(CUSTOMER, SUPPORT)
                        .requestMatchers(HttpMethod.POST, "/api/chat", "/api/chat/stream",
                                "/api/chat/multi-agent", "/api/chat/langgraph").hasAnyRole(CUSTOMER, SUPPORT)
                        .requestMatchers(HttpMethod.DELETE, "/api/chat/memory/{sessionId}").hasAnyRole(CUSTOMER, SUPPORT)
                        .requestMatchers(apiOrActuator).denyAll()
                        .anyRequest().authenticated())
                .formLogin(login -> login.defaultSuccessUrl("/", true).permitAll())
                .build();
    }

    @Bean
    PasswordEncoder passwordEncoder() {
        return PasswordEncoderFactories.createDelegatingPasswordEncoder();
    }

    @Bean
    UserDetailsService workspaceUsers(
            PasswordEncoder passwordEncoder,
            @Value("${copilot.security.customer-1001-password:}") String customer1001Password,
            @Value("${copilot.security.customer-1002-password:}") String customer1002Password,
            @Value("${copilot.security.support-password:}") String supportPassword) {
        var users = new InMemoryUserDetailsManager();
        addConfiguredUser(users, passwordEncoder, "U1001", CUSTOMER, customer1001Password);
        addConfiguredUser(users, passwordEncoder, "U1002", CUSTOMER, customer1002Password);
        addConfiguredUser(users, passwordEncoder, "S1001", SUPPORT, supportPassword);
        return users;
    }

    private static void addConfiguredUser(InMemoryUserDetailsManager users, PasswordEncoder encoder,
                                          String username, String role, String password) {
        if (!password.isBlank()) {
            users.createUser(User.withUsername(username).password(encoder.encode(password)).roles(role).build());
        }
    }
}
