package br.com.patarolucas.conciliador;

import java.nio.charset.StandardCharsets;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/users")
@Profile("demo")
@ConditionalOnProperty(prefix = "local.registration", name = "enabled", havingValue = "true")
public final class LocalUserRegistration {
    private final JdbcTemplate database;
    private final PasswordEncoder encoder;

    public LocalUserRegistration(JdbcTemplate database, PasswordEncoder encoder) {
        this.database = database;
        this.encoder = encoder;
    }

    public record RegistrationRequest(String login, String password) {}

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> register(@RequestBody RegistrationRequest request) {
        if (request == null || request.login() == null || request.password() == null) throw invalid();
        String login = request.login().trim().toLowerCase(Locale.ROOT);
        int passwordBytes = request.password().getBytes(StandardCharsets.UTF_8).length;
        if (!login.matches("[a-z0-9._-]{3,32}") || login.equals("ana") || login.equals("beto")
                || request.password().isBlank() || passwordBytes < 12 || passwordBytes > 72) throw invalid();

        UUID id = UUID.randomUUID();
        try {
            database.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)",
                id, login, encoder.encode(request.password()));
        } catch (DuplicateKeyException duplicate) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "LOGIN_UNAVAILABLE");
        } catch (DataAccessException failure) {
            throw new ResponseStatusException(HttpStatus.INTERNAL_SERVER_ERROR, "Cadastro indisponível");
        }
        return Map.of("id", id, "login", login);
    }

    private static ResponseStatusException invalid() {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, "Dados de cadastro inválidos");
    }
}
