package br.com.patarolucas.conciliador;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import java.util.regex.Pattern;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

@Component
final class IdempotencyService {
    private static final Pattern KEY = Pattern.compile("[\\x21-\\x7e]{1,100}");
    private final JdbcTemplate database;
    private final ObjectMapper mapper = new ObjectMapper();
    IdempotencyService(JdbcTemplate database) { this.database = database; }

    Map<String,Object> execute(UUID actor, String key, String canonical, Supplier<Map<String,Object>> action) {
        if (key == null || !KEY.matcher(key).matches()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Idempotency-Key inválida");
        UUID operation = UUID.randomUUID();
        int inserted = database.update("INSERT INTO requests(actor_id,key,canonical_request,status,response_json,operation_id) VALUES (?,?,?,201,'{}'::jsonb,?) ON CONFLICT(actor_id,key) DO NOTHING",
            actor, key, canonical, operation);
        if (inserted == 0) {
            var previous = database.queryForMap("SELECT canonical_request,response_json FROM requests WHERE actor_id=? AND key=?", actor, key);
            if (!canonical.equals(previous.get("canonical_request"))) throw new ResponseStatusException(HttpStatus.CONFLICT, "IDEMPOTENCY_CONFLICT");
            try {
                String json = String.valueOf(previous.get("response_json"));
                return mapper.readValue(json.getBytes(StandardCharsets.UTF_8), new TypeReference<Map<String,Object>>() {});
            } catch (IOException exception) { throw new IllegalStateException("Resposta idempotente inválida", exception); }
        }
        Map<String,Object> response = action.get();
        try {
            database.update("UPDATE requests SET response_json=?::jsonb WHERE actor_id=? AND key=?", mapper.writeValueAsString(response), actor, key);
        } catch (IOException exception) { throw new IllegalStateException("Não foi possível registrar resposta idempotente", exception); }
        return response;
    }
}
