package br.com.patarolucas.conciliador;

import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Profile;
import org.springframework.core.annotation.Order;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.core.env.Environment;

@Component
@Profile("demo")
@Order(20)
public final class DemoUserProvisioner implements ApplicationRunner {
    private final JdbcTemplate database;
    private final PasswordEncoder encoder;
    private final Environment environment;
    public DemoUserProvisioner(JdbcTemplate database, PasswordEncoder encoder, Environment environment) {
        this.database = database; this.encoder = encoder; this.environment = environment;
    }

    @Override public void run(ApplicationArguments args) {
        provision("ana", required("DEMO_ANA_PASSWORD"));
        provision("beto", required("DEMO_BETO_PASSWORD"));
    }

    private void provision(String login, String password) {
        UUID id = UUID.nameUUIDFromBytes(("saldonexo:" + login).getBytes(StandardCharsets.UTF_8));
        database.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?) ON CONFLICT(login) DO NOTHING",
            id, login, encoder.encode(password));
    }
    private String required(String key) {
        String value = environment.getProperty(key);
        if (value == null || value.isBlank()) throw new IllegalStateException(key + " must be set for the demo profile");
        return value;
    }
}
