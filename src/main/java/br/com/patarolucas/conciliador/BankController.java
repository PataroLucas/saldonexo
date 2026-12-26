package br.com.patarolucas.conciliador;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.sql.Timestamp;
import java.util.Base64;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.context.SecurityContextHolder;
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
    private final IdempotencyService idempotency;

    public BankController(JdbcTemplate database, PlatformTransactionManager manager, IdempotencyService idempotency) {
        this.database = database;
        this.manager = manager;
        this.idempotency = idempotency;
    }

    public record AccountRequest(String name, String type, BigDecimal initialBalance, UUID parentId, BigDecimal goal, String currency) {
        public AccountRequest(String name, String type, BigDecimal initialBalance) { this(name, type, initialBalance, null, null, null); }
        public AccountRequest(String name, String type, BigDecimal initialBalance, UUID parentId, BigDecimal goal) {
            this(name, type, initialBalance, parentId, goal, null);
        }
    }
    public record TransferRequest(UUID source, UUID destination, BigDecimal amount, Boolean serializable) {
        public TransferRequest {
            if (serializable == null) serializable = false;
        }
    }

    @PostMapping("/accounts")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String, Object> create(@RequestBody AccountRequest request,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        if (request.name() == null || request.name().isBlank() || request.name().trim().length() > 80 ||
            !List.of("ACCOUNT", "POCKET").contains(request.type() == null ? "" : request.type())) {
            throw invalid("Informe nome e tipo ACCOUNT ou POCKET");
        }
        if (request.initialBalance() != null && request.initialBalance().signum() != 0) throw invalid("Saldo inicial não é permitido");
        String requestedCurrency = normalizeCurrency(request.currency());
        BigDecimal normalizedGoal = request.goal() == null ? null : money(request.goal(), false);
        UUID owner = currentOwner();
        var transaction = new TransactionTemplate(manager);
        return transaction.execute(status -> {
            BigDecimal goal = request.goal() == null ? null : money(request.goal(), false);
            String currency = requestedCurrency == null ? "BRL" : requestedCurrency;
            if ("ACCOUNT".equals(request.type()) && (request.parentId() != null || goal != null)) throw invalid("Conta principal não aceita pai ou meta");
            if ("POCKET".equals(request.type())) {
                if (request.parentId() == null || goal == null) throw invalid("Caixinha exige conta principal e meta positiva");
                List<String> parents = database.query("SELECT currency FROM accounts WHERE id=? AND owner_id=? AND state='ACTIVE' AND type='ACCOUNT' FOR UPDATE",
                    (rows, index) -> rows.getString(1), request.parentId(), owner);
                if (parents.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
                String parentCurrency = parents.get(0);
                if (requestedCurrency != null && !requestedCurrency.equals(parentCurrency)) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Operação incompatível");
                }
                currency = parentCurrency;
            }
            final String effectiveCurrency = currency;
            String canonical = "POST /api/v1/accounts|" + request.name().trim() + "|" + request.type() + "|" + request.parentId() + "|" + normalizedGoal
                + ("USD".equals(effectiveCurrency) ? "|USD" : "");
            return idempotency.execute(owner, key, canonical, () -> {
                BigDecimal balance = BigDecimal.ZERO.setScale(2);
                UUID id = UUID.randomUUID();
                database.update("INSERT INTO accounts(id,name,type,balance,owner_id,parent_id,goal,currency,state) VALUES (?,?,?,?,?,?,?,?, 'ACTIVE')",
                    id, request.name().trim(), request.type(), balance, owner, request.parentId(), goal, effectiveCurrency);
                return account(id);
            });
        });
    }

    public Map<String,Object> create(AccountRequest request) { return create(request, null); }

    @GetMapping("/accounts/{id}")
    public Map<String, Object> account(@PathVariable UUID id) {
        var rows = database.queryForList("""
            SELECT a.id,a.name,a.type,a.balance,a.parent_id,a.goal,a.currency,
                   CASE WHEN a.type='ACCOUNT' THEN a.balance ELSE 0.00::numeric END AS free,
                   CASE WHEN a.type='ACCOUNT' THEN COALESCE((SELECT SUM(p.balance) FROM accounts p WHERE p.parent_id=a.id AND p.owner_id=a.owner_id AND p.state='ACTIVE'),0) ELSE a.balance END AS reserved,
                   CASE WHEN a.type='ACCOUNT' THEN a.balance+COALESCE((SELECT SUM(p.balance) FROM accounts p WHERE p.parent_id=a.id AND p.owner_id=a.owner_id AND p.state='ACTIVE'),0) ELSE a.balance END AS total
              FROM accounts a WHERE a.id=? AND a.owner_id=? AND a.state='ACTIVE'
            """, id, currentOwner());
        if (rows.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
        return rows.get(0);
    }

    @GetMapping("/accounts/{id}/transactions")
    public ResponseEntity<List<Map<String,Object>>> history(@PathVariable UUID id,
            @RequestParam(required=false) Integer limit, @RequestParam(required=false) String cursor) {
        account(id);
        int pageSize = limit == null ? 20 : limit;
        if (pageSize < 1 || pageSize > 100) throw invalid("limit deve estar entre 1 e 100");
        Instant before = null; UUID beforeId = null;
        if (cursor != null) {
            try {
                String decoded = new String(Base64.getUrlDecoder().decode(cursor), StandardCharsets.UTF_8);
                String[] parts = decoded.split("\\|", -1);
                if (parts.length != 3 || !id.equals(UUID.fromString(parts[0]))) throw new IllegalArgumentException();
                before = Instant.parse(parts[1]); beforeId = UUID.fromString(parts[2]);
            } catch (RuntimeException exception) { throw invalid("cursor inválido"); }
        }
        List<Map<String,Object>> rows;
        String sql = "SELECT id,kind,created_at,source,destination,amount,currency FROM transfers WHERE (source=? OR destination=?) AND kind<>'LEGACY'";
        if (before == null) {
            rows = database.queryForList(sql + " ORDER BY created_at DESC,id DESC LIMIT ?", id,id,pageSize+1);
        } else {
            rows = database.queryForList(sql + " AND (created_at,id) < (?,?) ORDER BY created_at DESC,id DESC LIMIT ?",
                id,id,Timestamp.from(before),beforeId,pageSize+1);
        }
        boolean more = rows.size() > pageSize;
        if (more) rows = new java.util.ArrayList<>(rows.subList(0,pageSize));
        List<Map<String,Object>> data = rows.stream().map(row -> {
            boolean outgoing = id.equals(row.get("source"));
            Map<String,Object> item = new java.util.LinkedHashMap<>();
            item.put("id",row.get("id")); item.put("kind",row.get("kind")); item.put("created_at",row.get("created_at"));
            item.put("source",row.get("source")); item.put("destination",row.get("destination"));
            item.put("amount",row.get("amount")); item.put("direction",outgoing ? "OUT" : "IN"); item.put("currency",row.get("currency"));
            return item;
        }).toList();
        var response = ResponseEntity.ok();
        if (more && !rows.isEmpty()) {
            Map<String,Object> last = rows.get(rows.size()-1);
            Object timestamp = last.get("created_at");
            Instant created = timestamp instanceof Timestamp value ? value.toInstant()
                : timestamp instanceof java.time.OffsetDateTime value ? value.toInstant() : Instant.parse(String.valueOf(timestamp));
            String encoded = id + "|" + created + "|" + last.get("id");
            response.header("X-Next-Cursor", Base64.getUrlEncoder().withoutPadding().encodeToString(encoded.getBytes(StandardCharsets.UTF_8)));
        }
        return response.body(data);
    }

    @PostMapping("/transfers")
    @ResponseStatus(HttpStatus.CREATED)
    public Map<String,Object> transfer(@RequestBody TransferRequest request,
            @RequestHeader(value="Idempotency-Key", required=false) String key) {
        BigDecimal amount = money(request.amount(), false);
        if (request.source() == null || request.destination() == null || request.source().equals(request.destination())) {
            throw invalid("Informe duas contas distintas");
        }
        var transaction = new TransactionTemplate(manager);
        transaction.setIsolationLevel(request.serializable() ? TransactionDefinition.ISOLATION_SERIALIZABLE : TransactionDefinition.ISOLATION_READ_COMMITTED);
        UUID owner = currentOwner();
        for (int attempt = 0; attempt < 2; attempt++) {
          try {
            return transaction.execute(status -> {
                List<String> sourceCurrencies = database.query(
                    "SELECT currency FROM accounts WHERE id=? AND owner_id=? AND state='ACTIVE'",
                    (rows, index) -> rows.getString(1), request.source(), owner);
                if (sourceCurrencies.isEmpty()) throw new ResponseStatusException(HttpStatus.NOT_FOUND, "Conta inexistente");
                String sourceCurrency = sourceCurrencies.get(0);
                String canonical = "POST /api/v1/transfers|" + request.source() + "|" + request.destination() + "|" + amount.toPlainString() + "|" + request.serializable()
                    + ("USD".equals(sourceCurrency) ? "|USD" : "");
                return idempotency.execute(owner, key, canonical, () -> {
                // Lock both accounts in a deterministic database order to avoid opposite-direction deadlocks.
                var accounts = database.queryForList("SELECT id,balance,type,parent_id,owner_id,currency FROM accounts WHERE id IN (?,?) AND state='ACTIVE' ORDER BY id FOR UPDATE",
                    request.source(),request.destination());
                if (accounts.size() != 2) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta inexistente");
                var source = accounts.stream().filter(row -> request.source().equals(row.get("id"))).findFirst().orElseThrow();
                var destination = accounts.stream().filter(row -> request.destination().equals(row.get("id"))).findFirst().orElseThrow();
                if (!owner.equals(source.get("owner_id"))) throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta inexistente");
                String destinationType = String.valueOf(destination.get("type"));
                if ("POCKET".equals(destinationType) && !owner.equals(destination.get("owner_id"))) {
                    throw new ResponseStatusException(HttpStatus.NOT_FOUND,"Conta inexistente");
                }
                if (!source.get("currency").equals(destination.get("currency"))) {
                    throw new ResponseStatusException(HttpStatus.CONFLICT, "Operação incompatível");
                }
                String currency = String.valueOf(source.get("currency"));
                String sourceType = String.valueOf(source.get("type"));
                String kind;
                if ("ACCOUNT".equals(sourceType) && "ACCOUNT".equals(destinationType)) kind = "TRANSFER";
                else if ("ACCOUNT".equals(sourceType) && "POCKET".equals(destinationType)
                        && request.source().equals(destination.get("parent_id"))) kind = "RESERVE";
                else if ("POCKET".equals(sourceType) && "ACCOUNT".equals(destinationType)
                        && request.destination().equals(source.get("parent_id"))) kind = "REDEEM";
                else throw new ResponseStatusException(HttpStatus.CONFLICT, "Vínculo entre contas inválido");
                int updated = database.update("UPDATE accounts SET balance=balance-? WHERE id=? AND owner_id=? AND balance>=?",
                    amount,request.source(),owner,amount);
                if (updated != 1) throw new ResponseStatusException(HttpStatus.CONFLICT,"Saldo insuficiente");
                BigDecimal destinationBalance = (BigDecimal) destination.get("balance");
                if (destinationBalance.add(amount).precision() > 18) throw new ResponseStatusException(HttpStatus.CONFLICT, "Limite de saldo excedido");
                int credited = database.update("UPDATE accounts SET balance=balance+? WHERE id=? AND state='ACTIVE'", amount,request.destination());
                if (credited != 1) throw new IllegalStateException("Crédito não foi aplicado a uma conta ativa");
                UUID id = UUID.randomUUID();
                int journaled = database.update("INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,?,?,?,?,?,?)",
                    id,request.source(),request.destination(),amount,kind,owner,currency);
                if (journaled != 1) throw new IllegalStateException("Lançamento não foi gravado");
                return Map.of("id",id,"amount",amount,"kind",kind,"status","COMPLETED");
                });
            });
          } catch (RuntimeException exception) {
                if (!retryable(exception) || attempt == 1) {
                if (retryable(exception)) throw new ResponseStatusException(HttpStatus.CONFLICT,"Conflito transacional; tente novamente");
                throw exception;
            }
            try { Thread.sleep(ThreadLocalRandom.current().nextLong(10, 31)); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new ResponseStatusException(HttpStatus.CONFLICT,"Conflito transacional; tente novamente");
            }
          }
        }
        throw new ResponseStatusException(HttpStatus.CONFLICT,"Conflito transacional; tente novamente");
    }

    public Map<String,Object> transfer(TransferRequest request) { return transfer(request, null); }

    private UUID currentOwner() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null || !authentication.isAuthenticated() || "anonymousUser".equals(authentication.getPrincipal())) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Autenticação necessária");
        }
        try {
            return database.queryForObject("SELECT id FROM users WHERE login=?", UUID.class, authentication.getName());
        } catch (org.springframework.dao.EmptyResultDataAccessException exception) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Titular inválido");
        }
    }

    private static ResponseStatusException invalid(String reason) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, reason);
    }

    private static boolean retryable(Throwable failure) {
        for (Throwable current = failure; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql && ("40001".equals(sql.getSQLState()) || "40P01".equals(sql.getSQLState()))) return true;
        }
        return failure instanceof CannotSerializeTransactionException;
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

    private static String normalizeCurrency(String value) {
        if (value == null) return null;
        String currency = value.trim().toUpperCase(Locale.ROOT);
        if (!List.of("BRL", "USD").contains(currency)) throw invalid("Moeda inválida");
        return currency;
    }
}
