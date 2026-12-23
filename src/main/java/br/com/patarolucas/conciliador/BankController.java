package br.com.patarolucas.conciliador;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.CannotSerializeTransactionException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/api/v1")
public class BankController {
    private final JdbcTemplate database;
    private final PlatformTransactionManager manager;

    public BankController(JdbcTemplate database, PlatformTransactionManager manager) {
        this.database = database;
        this.manager = manager;
    }

    public record AccountRequest(String name, String type, BigDecimal initialBalance) {}
    public record TransferRequest(UUID source, UUID destination, BigDecimal amount, boolean serializable) {}

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody AccountRequest request) {
        if (request.name() == null || request.name().isBlank() ||
            !List.of("ACCOUNT", "POCKET").contains(request.type() == null ? "" : request.type())) {
            throw invalid("Informe nome e tipo ACCOUNT ou POCKET");
        }
        BigDecimal balance = money(request.initialBalance(), true);
        UUID id = UUID.randomUUID();
        database.update("INSERT INTO accounts(id,name,type,balance) VALUES (?,?,?,?)", id, request.name(), request.type(), balance);
        return account(id);
    }

    @GetMapping("/accounts/{id}")
    public Map<String, Object> account(@PathVariable UUID id) {
        var rows = database.queryForList("SELECT * FROM accounts WHERE id=?", id);
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
        return rows.get(0);
    }

    @GetMapping("/accounts/{id}/transactions")
    public List<Map<String,Object>> history(@PathVariable UUID id) {
        account(id);
        return database.queryForList("SELECT * FROM transfers WHERE source=? OR destination=? ORDER BY created_at DESC", id,id);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> transfer(@RequestBody TransferRequest request) {
        BigDecimal amount = money(request.amount(), false);
        if (request.source() == null || request.destination() == null || request.source().equals(request.destination())) {
            throw invalid("Informe duas contas distintas");
        }
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(request.serializable() ? TransactionDefinition.ISOLATION_SERIALIZABLE : TransactionDefinition.ISOLATION_READ_COMMITTED);
        try {
            return transaction.execute(status -> {
                // Lock both accounts in a deterministic database order to avoid opposite-direction deadlocks.
                var accounts = database.queryForList("SELECT id,balance FROM accounts WHERE id IN (?,?) ORDER BY id FOR UPDATE",
                    request.source(),request.destination());
                if (accounts.size() != 2) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta inexistente");
                int updated = database.update("UPDATE accounts SET balance=balance-? WHERE id=? AND balance>=?",
                    amount,request.source(),amount);
                if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Saldo insuficiente");
                database.update("UPDATE accounts SET balance=balance+? WHERE id=?", amount,request.destination());
                UUID id = UUID.randomUUID();
                database.update("INSERT INTO transfers(id,source,destination,amount) VALUES (?,?,?,?)",
                    id,request.source(),request.destination(),amount);
                return Map.of("id",id,"amount",amount,"status","COMPLETED");
            });
        } catch (CannotSerializeTransactionException exception) {
            throw new ResponseStatusException(HttpStatus.CONFLICT,"Conflito de serialização; tente novamente");
        }
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static BigDecimal money(BigDecimal value, boolean allowZero) {
        if (value == null || value.signum() < 0 || (!allowZero && value.signum() == 0)) throw invalid("Valor inválido");
        try {
            BigDecimal amount = value.setScale(2, RoundingMode.UNNECESSARY);
            if (amount.precision() > 18) throw invalid("Valor fora do limite");
            return amount;
        } catch (ArithmeticException exception) {
            throw invalid("Use até duas casas decimais");
        }
    }
}
