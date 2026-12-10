package ro.upt.laundry.core.auth;

import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;

@Configuration(proxyBeanMethods = false)
@Profile("local")
class LocalAdminSeed {
    @Bean
    ApplicationRunner localAdministrator(JdbcTemplate jdbc, PasswordEncoder passwords) {
        return args -> jdbc.update("""
                UPDATE users
                SET username = 'admin', password_hash = ?, local_demo = TRUE
                WHERE email = 'admin@upt.ro' AND role = 'ADMIN'
                  AND username IS NULL AND password_hash IS NULL
                  AND NOT EXISTS (SELECT 1 FROM users WHERE lower(username) = 'admin')
                """, passwords.encode("admin"));
    }
}
