package br.com.patarolucas.conciliador;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.mock.env.MockEnvironment;

class LocalRegistrationConfigurationTest {
    private final ApplicationContextRunner runner = new ApplicationContextRunner()
        .withUserConfiguration(LocalUserRegistration.class)
        .withBean(JdbcTemplate.class, () -> new JdbcTemplate(new DriverManagerDataSource()))
        .withBean(org.springframework.security.crypto.password.PasswordEncoder.class, BCryptPasswordEncoder::new);

    @Test void registrationControllerRequiresDemoProfileAndExplicitOptIn() {
        runner.run(context -> assertFalse(context.containsBean("localUserRegistration")));
        runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("demo"))
            .withPropertyValues("local.registration.enabled=false")
            .run(context -> assertFalse(context.containsBean("localUserRegistration")));
        runner.withInitializer(context -> context.getEnvironment().setActiveProfiles("demo"))
            .withPropertyValues("local.registration.enabled=true")
            .run(context -> assertTrue(context.containsBean("localUserRegistration")));
    }

    @Test void enabledRegistrationFailsClosedForNonLoopbackBind() {
        MockEnvironment external = new MockEnvironment().withProperty("server.address", "0.0.0.0");
        assertThrows(IllegalStateException.class, () -> new LocalRegistrationLoopbackGuard(external));
        new LocalRegistrationLoopbackGuard(new MockEnvironment().withProperty("server.address", "127.0.0.1"));
    }
}
