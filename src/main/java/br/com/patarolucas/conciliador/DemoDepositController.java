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
        if (amount.precision() > 18) throw new ResponseStatusException(HttpStatus.CONFLICT, "Limite de depósito excedido");
        UUID actor = database.queryForObject("SELECT id FROM users WHERE login=?", UUID.class,
            SecurityContextHolder.getContext().getAuthentication().getName());
        var destination = database.queryForList("SELECT currency FROM accounts WHERE id=? AND owner_id=? AND state='ACTIVE' AND type='ACCOUNT'",
            request.destination(), actor);
        if (destination.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
        String currency = String.valueOf(destination.get(0).get("currency"));
        if (!"BRL".equals(currency) && !"USD".equals(currency)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Operação incompatível");
        BigDecimal cap = new BigDecimal("100.00");
        if (amount.compareTo(cap) > 0) throw new ResponseStatusException(HttpStatus.CONFLICT, "Limite de depósito excedido");
        var transaction = new TransactionTemplate(manager);
        String canonical = "POST /api/v1/demo/deposits|" + request.destination() + "|" + amount.toPlainString()
            + ("USD".equals(currency) ? "|USD" : "");
        return transaction.execute(status -> {
            // Serialize deposits before the idempotency row takes a foreign-key lock on the actor.
            database.queryForObject("SELECT id FROM users WHERE id=? FOR NO KEY UPDATE", UUID.class, actor);
            return idempotency.execute(actor, key, canonical, () -> {
                var account = database.queryForList("SELECT id,currency FROM accounts WHERE id=? AND owner_id=? AND state='ACTIVE' AND type='ACCOUNT' FOR UPDATE", request.destination(), actor);
                if (account.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
                String lockedCurrency = String.valueOf(account.get(0).get("currency"));
                if (!currency.equals(lockedCurrency)) throw new ResponseStatusException(HttpStatus.CONFLICT, "Operação incompatível");
                if (database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency=? AND kind='DEMO_DEPOSIT'", Integer.class, actor, currency) > 0) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Depósito demo já utilizado");
                }
                int credited = database.update("UPDATE accounts SET balance=balance+? WHERE id=? AND owner_id=? AND currency=?", amount, request.destination(), actor, currency);
                if (credited != 1) throw new IllegalStateException("Depósito não foi aplicado à conta");
                UUID operation = UUID.randomUUID();
                int journaled = database.update("INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,NULL,?,?,'DEMO_DEPOSIT',?,?)",
                    operation, request.destination(), amount, actor, currency);
                if (journaled != 1) throw new IllegalStateException("Lançamento demo não foi gravado");
                return Map.of("id", operation, "amount", amount, "kind", "DEMO_DEPOSIT", "currency", currency, "status", "COMPLETED");
            });
        });
    }
}
