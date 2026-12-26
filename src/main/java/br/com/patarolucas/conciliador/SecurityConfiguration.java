package br.com.patarolucas.conciliador;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.userdetails.User;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;

@Configuration
public class SecurityConfiguration {
    @Bean PasswordEncoder passwordEncoder() { return new BCryptPasswordEncoder(); }

    @Bean UserDetailsService users(JdbcTemplate database) {
        return username -> {
            try {
                return database.queryForObject("SELECT login,password_hash FROM users WHERE login=?",
                    (row, index) -> User.withUsername(row.getString(1)).password(row.getString(2)).roles("USER").build(), username);
            } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
                throw new UsernameNotFoundException("Usuário inválido");
            }
        };
    }

    @Bean SecurityFilterChain security(HttpSecurity http, Environment environment) throws Exception {
        boolean registrationEnabled = environment.acceptsProfiles(Profiles.of("demo"))
            && environment.getProperty("local.registration.enabled", Boolean.class, false);
        return http.authorizeHttpRequests(auth -> {
                auth.requestMatchers(HttpMethod.GET, "/actuator/health").permitAll();
                if (registrationEnabled) {
                    auth.requestMatchers(HttpMethod.GET, "/api/v1/csrf").permitAll();
                    auth.requestMatchers(HttpMethod.POST, "/api/v1/users").permitAll();
                }
                auth.anyRequest().authenticated();
            })
            .httpBasic(basic -> basic.authenticationEntryPoint((request,response,failure) ->
                SecurityErrors.write(response,401,"AUTHENTICATION_REQUIRED","Autenticação necessária")))
            .formLogin(form -> form.disable())
            .exceptionHandling(errors -> errors
                .authenticationEntryPoint((request,response,failure) -> SecurityErrors.write(response,401,"AUTHENTICATION_REQUIRED","Autenticação necessária"))
                .accessDeniedHandler((request,response,failure) -> SecurityErrors.write(response,403,"CSRF_FORBIDDEN","Requisição não autorizada")))
            .build();
    }
}
