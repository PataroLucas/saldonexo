package br.com.patarolucas.conciliador;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1/demo/deposits")
@Profile("demo")
final class DemoDepositController {
    record DepositRequest(UUID destination, BigDecimal amount) {}
    private final JdbcTemplate database;
    private final PlatformTransactionManager manager;
    private final IdempotencyService idempotency;
    DemoDepositController(JdbcTemplate database, PlatformTransactionManager manager, IdempotencyService idempotency) {
        this.database = database; this.manager = manager; this.idempotency = idempotency;
    }

    @PostMapping
    @ResponseStatus(HttpStatus.CREATED)
    Map<String,Object> deposit(@RequestBody DepositRequest request,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        if (request.destination() == null || request.amount() == null || request.amount().signum() <= 0) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Destino e valor positivo são obrigatórios");
        }
        BigDecimal amount;
        try { amount = request.amount().setScale(2, RoundingMode.UNNECESSARY); }
        catch (ArithmeticException exception) { throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Use até duas casas decimais"); }
        if (amount.precision() > 18 || amount.compareTo(new BigDecimal("100.00")) > 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Limite de depósito excedido");
        UUID actor = database.queryForObject("SELECT id FROM users WHERE login=?", UUID.class,
            SecurityContextHolder.getContext().getAuthentication().getName());
        var transaction = new TransactionTemplate(manager);
        String canonical = "POST /api/v1/demo/deposits|" + request.destination() + "|" + amount.toPlainString();
        return transaction.execute(status -> idempotency.execute(actor, key, canonical, () -> {
            database.queryForObject("SELECT id FROM users WHERE id=? FOR UPDATE",UUID.class,actor);
            var account = database.queryForList("SELECT id FROM accounts WHERE id=? AND owner_id=? AND state='ACTIVE' AND type='ACCOUNT' FOR UPDATE", request.destination(), actor);
            if (account.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
            if (database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND kind='DEMO_DEPOSIT'", Integer.class, actor) > 0) {
                throw new ResponseStatusException(HttpStatus.CONFLICT, "Depósito demo já utilizado");
            }
            database.update("UPDATE accounts SET balance=balance+? WHERE id=? AND owner_id=?", amount, request.destination(), actor);
            UUID operation = UUID.randomUUID();
            database.update("INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,NULL,?,?,'DEMO_DEPOSIT',?,'BRL')",
                operation, request.destination(), amount, actor);
            return Map.of("id", operation, "amount", amount, "kind", "DEMO_DEPOSIT", "status", "COMPLETED");
        }));
    }
}
