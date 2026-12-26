package br.com.patarolucas.conciliador;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.List;
import java.util.Map;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.dao.DataAccessException;
import org.springframework.dao.DataIntegrityViolationException;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(properties = {
    "spring.profiles.active=demo", "local.registration.enabled=false",
    "DEMO_ANA_PASSWORD=test-password-ana-123", "DEMO_BETO_PASSWORD=test-password-beto-123"
})
class BankIntegrationTest {
    @Autowired BankController bank;
    @Autowired JdbcTemplate database;
    @Autowired SchemaMigrations migrations;
    @Autowired DemoDepositController deposits;
    private UUID owner;
    private UUID foreignOwner;
    private String login;

    @BeforeEach void authenticate() {
        owner = UUID.randomUUID(); login = "bank-test-" + owner;
        database.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)", owner, login, "unused-test-hash");
        SecurityContextHolder.getContext().setAuthentication(
            UsernamePasswordAuthenticationToken.authenticated(login, "unused", List.of()));
    }

    @AfterEach void cleanup() {
        database.update("DELETE FROM requests WHERE actor_id=?", owner);
        database.update("DELETE FROM transfers WHERE actor_id=?", owner);
        database.update("DELETE FROM accounts WHERE owner_id=?", owner);
        database.update("DELETE FROM users WHERE id=?", owner);
        if (foreignOwner != null) {
            database.update("DELETE FROM transfers WHERE source IN (SELECT id FROM accounts WHERE owner_id=?) OR destination IN (SELECT id FROM accounts WHERE owner_id=?)", foreignOwner, foreignOwner);
            database.update("DELETE FROM accounts WHERE owner_id=?", foreignOwner);
            database.update("DELETE FROM users WHERE id=?", foreignOwner);
        }
        SecurityContextHolder.clearContext();
    }

    @Test void transfersAndRollback() throws Exception {
        UUID a = (UUID) bank.create(new BankController.AccountRequest("Conta", "ACCOUNT", BigDecimal.ZERO), "create-account").get("id");
        database.update("UPDATE accounts SET balance=100.00 WHERE id=?", a);
        UUID b = (UUID) bank.create(new BankController.AccountRequest("Reserva", "POCKET", BigDecimal.ZERO,
            a, new BigDecimal("200.00")), "create-pocket").get("id");
        bank.transfer(new BankController.TransferRequest(a,b,new BigDecimal("25.00"),false), "reserve-1");
        bank.transfer(new BankController.TransferRequest(a,b,new BigDecimal("25.00"),true), "reserve-2");
        migrations.migrate();
        migrations.migrate();
        assertEquals(1, database.queryForObject("SELECT count(*) FROM schema_migrations WHERE version=4", Integer.class));
        assertThrows(ResponseStatusException.class, () -> bank.transfer(new BankController.TransferRequest(a,b,new BigDecimal("51.00"),false), "insufficient"));
        assertEquals(new BigDecimal("50.00"),bank.account(a).get("balance"));
        assertEquals(new BigDecimal("50.00"),bank.account(b).get("balance"));
        assertEquals(0,((BigDecimal)bank.account(b).get("free")).compareTo(BigDecimal.ZERO));
        assertEquals(new BigDecimal("50.00"),bank.account(b).get("reserved"));
        assertEquals(new BigDecimal("50.00"),bank.account(b).get("total"));
        assertEquals(2,bank.history(a, 20, null).getBody().size());

        foreignOwner=UUID.randomUUID();
        database.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)",foreignOwner,"foreign-"+foreignOwner,"unused-test-hash");
        UUID foreignAccount=UUID.randomUUID(), foreignPocket=UUID.randomUUID();
        database.update("INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES (?,?,'ACCOUNT',0,?,'BRL','ACTIVE')",foreignAccount,"Foreign account",foreignOwner);
        database.update("INSERT INTO accounts(id,name,type,balance,owner_id,parent_id,goal,currency,state) VALUES (?,?,'POCKET',0,?,?,200,'BRL','ACTIVE')",foreignPocket,"Foreign pocket",foreignOwner,foreignAccount);
        ResponseStatusException denied=assertThrows(ResponseStatusException.class,()->bank.transfer(new BankController.TransferRequest(a,foreignPocket,BigDecimal.ONE,false),"foreign-pocket"));
        assertEquals(404,denied.getStatusCode().value());

        java.sql.Timestamp tiedTime=java.sql.Timestamp.from(java.time.Instant.parse("2030-01-01T00:00:00Z"));
        java.util.Set<UUID> tiedIds=new java.util.HashSet<>();
        for(int index=0;index<3;index++) {
            UUID id=UUID.randomUUID(); tiedIds.add(id);
            database.update("INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency,created_at) VALUES (?,?,?,1,'TRANSFER',?,'BRL',?)",id,a,b,owner,tiedTime);
        }
        var firstPage=bank.history(a,2,null);
        String cursor=firstPage.getHeaders().getFirst("X-Next-Cursor");
        assertNotNull(cursor);
        var secondPage=bank.history(a,2,cursor);
        java.util.List<UUID> pageIds=java.util.stream.Stream.concat(firstPage.getBody().stream(),secondPage.getBody().stream())
            .map(row->(UUID)row.get("id")).toList();
        assertEquals(4,pageIds.size());
        assertEquals(4,new java.util.HashSet<>(pageIds).size());
        assertTrue(pageIds.containsAll(tiedIds));
        ResponseStatusException invalidCursor=assertThrows(ResponseStatusException.class,()->bank.history(a,2,"not-a-cursor"));
        assertEquals(400,invalidCursor.getStatusCode().value());
        ResponseStatusException wrongAccountCursor=assertThrows(ResponseStatusException.class,()->bank.history(b,2,cursor));
        assertEquals(400,wrongAccountCursor.getStatusCode().value());
    }

    @Test void usdAccountsPocketsTransfersAndCurrencyRejectionsStayConsistent() {
        UUID usd = (UUID) bank.create(new BankController.AccountRequest("USD principal", "ACCOUNT", BigDecimal.ZERO, null, null, "usd"), "usd-account").get("id");
        assertEquals("USD", bank.account(usd).get("currency"));
        UUID usdPocket = (UUID) bank.create(new BankController.AccountRequest("USD reserva", "POCKET", BigDecimal.ZERO,
            usd, new BigDecimal("200.00")), "usd-pocket").get("id");
        assertEquals("USD", bank.account(usdPocket).get("currency"));
        UUID usdExplicitPocket = (UUID) bank.create(new BankController.AccountRequest("USD reserva explícita", "POCKET", BigDecimal.ZERO,
            usd, new BigDecimal("200.00"), "USD"), "usd-pocket-explicit").get("id");
        assertEquals("USD", bank.account(usdExplicitPocket).get("currency"));
        Map<String,Object> usdDeposit = deposits.deposit(new DemoDepositController.DepositRequest(usd, new BigDecimal("100.00")), "usd-deposit");
        assertEquals("USD", usdDeposit.get("currency"));
        UUID usdDepositId = (UUID) usdDeposit.get("id");
        Map<String,Object> usdReplay = deposits.deposit(new DemoDepositController.DepositRequest(usd, new BigDecimal("100.00")), "usd-deposit");
        assertEquals(usdDepositId, UUID.fromString(String.valueOf(usdReplay.get("id"))));
        assertEquals(1, database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency='USD' AND kind='DEMO_DEPOSIT'", Integer.class, owner));
        assertEquals(new BigDecimal("100.00"), bank.account(usd).get("balance"));
        ResponseStatusException usdOverLimit = assertThrows(ResponseStatusException.class, () -> deposits.deposit(
            new DemoDepositController.DepositRequest(usd, new BigDecimal("100.01")), "usd-over-limit"));
        assertEquals(409, usdOverLimit.getStatusCode().value());
        ResponseStatusException usdSecond = assertThrows(ResponseStatusException.class, () -> deposits.deposit(
            new DemoDepositController.DepositRequest(usd, new BigDecimal("1.00")), "usd-second"));
        assertEquals(409, usdSecond.getStatusCode().value());

        UUID brl = (UUID) bank.create(new BankController.AccountRequest("BRL principal", "ACCOUNT", BigDecimal.ZERO), "brl-account").get("id");
        assertEquals("BRL", bank.account(brl).get("currency"));
        Map<String,Object> brlDeposit = deposits.deposit(new DemoDepositController.DepositRequest(brl, new BigDecimal("100.00")), "brl-deposit");
        assertEquals("BRL", brlDeposit.get("currency"));
        assertEquals(new BigDecimal("100.00"), bank.account(brl).get("balance"));
        assertEquals(2, database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND kind='DEMO_DEPOSIT'", Integer.class, owner));
        ResponseStatusException brlSecond = assertThrows(ResponseStatusException.class, () -> deposits.deposit(
            new DemoDepositController.DepositRequest(brl, BigDecimal.ONE), "brl-second"));
        assertEquals(409, brlSecond.getStatusCode().value());
        UUID brlPocket = (UUID) bank.create(new BankController.AccountRequest("BRL reserva", "POCKET", BigDecimal.ZERO,
            brl, new BigDecimal("200.00")), "brl-pocket").get("id");
        assertEquals("BRL", bank.account(brlPocket).get("currency"));
        assertThrows(DataIntegrityViolationException.class, () -> database.update(
            "INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES (?,?,'ACCOUNT',0,?,NULL,'ACTIVE')",
            UUID.randomUUID(), "DB missing currency", owner));
        assertThrows(DataIntegrityViolationException.class, () -> database.update(
            "INSERT INTO accounts(id,name,type,balance,owner_id,parent_id,goal,currency,state) VALUES (?,?,'POCKET',0,?,?,NULL,'USD','ACTIVE')",
            UUID.randomUUID(), "DB missing goal", owner, usd));
        assertThrows(DataIntegrityViolationException.class, () -> database.update(
            "INSERT INTO accounts(id,name,type,balance,owner_id,parent_id,goal,currency,state) VALUES (?,?,'POCKET',0,?,?,50,'BRL','ACTIVE')",
            UUID.randomUUID(), "DB mismatch", owner, usd));
        assertThrows(DataIntegrityViolationException.class, () -> database.update(
            "INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,?,?,1,'TRANSFER',?,'USD')",
            UUID.randomUUID(), usd, brl, owner));
        assertThrows(DataIntegrityViolationException.class, () -> database.update(
            "INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,?,?,1,'TRANSFER',?,NULL)",
            UUID.randomUUID(), usd, usdPocket, owner));
        assertThrows(DataIntegrityViolationException.class, () -> database.update(
            "INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,NULL,?,1,'DEMO_DEPOSIT',?,NULL)",
            UUID.randomUUID(), usd, owner));

        int accountsBeforeInvalid = database.queryForObject("SELECT count(*) FROM accounts WHERE owner_id=?", Integer.class, owner);
        ResponseStatusException unsupported = assertThrows(ResponseStatusException.class, () -> bank.create(
            new BankController.AccountRequest("Bad currency", "ACCOUNT", BigDecimal.ZERO, null, null, "EUR"), "bad-currency"));
        assertEquals(400, unsupported.getStatusCode().value());
        ResponseStatusException mismatchedPocket = assertThrows(ResponseStatusException.class, () -> bank.create(
            new BankController.AccountRequest("Mismatch", "POCKET", BigDecimal.ZERO, usd, new BigDecimal("50.00"), "BRL"), "mismatch-pocket"));
        assertEquals(409, mismatchedPocket.getStatusCode().value());
        assertEquals(accountsBeforeInvalid, database.queryForObject("SELECT count(*) FROM accounts WHERE owner_id=?", Integer.class, owner));

        ResponseStatusException crossCurrency = assertThrows(ResponseStatusException.class, () -> bank.transfer(
            new BankController.TransferRequest(usd, brl, new BigDecimal("10.00"), false), "cross-currency"));
        assertEquals(409, crossCurrency.getStatusCode().value());
        assertEquals("Operação incompatível", crossCurrency.getReason());
        assertEquals(new BigDecimal("100.00"), bank.account(usd).get("balance"));
        assertEquals(0, database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND kind='TRANSFER'", Integer.class, owner));
        assertEquals(0, database.queryForObject("SELECT count(*) FROM requests WHERE actor_id=? AND key='cross-currency'", Integer.class, owner));

        bank.transfer(new BankController.TransferRequest(usd, usdPocket, new BigDecimal("25.00"), false), "usd-reserve");
        bank.transfer(new BankController.TransferRequest(usdPocket, usd, new BigDecimal("5.00"), false), "usd-redeem");
        assertEquals(new BigDecimal("80.00"), bank.account(usd).get("balance"));
        assertEquals(new BigDecimal("20.00"), bank.account(usdPocket).get("balance"));
        assertEquals(3, database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency='USD'", Integer.class, owner));
        var statement = bank.history(usd, 20, null).getBody();
        assertNotNull(statement);
        assertEquals(3, statement.size());
        assertTrue(statement.stream().allMatch(row -> "USD".equals(row.get("currency"))));
        assertEquals(java.util.Set.of("DEMO_DEPOSIT", "RESERVE", "REDEEM"),
            statement.stream().map(row -> row.get("kind")).collect(java.util.stream.Collectors.toSet()));
    }

    @Test void brlAccountAndTransferIdempotencyCanonicalsRemainCompatible() {
        UUID expectedId = UUID.randomUUID();
        String accountCanonical = "POST /api/v1/accounts|Old account|ACCOUNT|null|null";
        database.update("INSERT INTO requests(actor_id,key,canonical_request,status,response_json,operation_id) VALUES (?,?,?,201,?::jsonb,?)",
            owner, "old-account-key", accountCanonical, "{\"id\":\"" + expectedId + "\"}", expectedId);
        Map<String,Object> accountReplay = bank.create(new BankController.AccountRequest("Old account", "ACCOUNT", BigDecimal.ZERO), "old-account-key");
        assertEquals(expectedId, UUID.fromString(String.valueOf(accountReplay.get("id"))));
        assertEquals(0, database.queryForObject("SELECT count(*) FROM accounts WHERE id=?", Integer.class, expectedId));

        UUID usdId = (UUID) bank.create(new BankController.AccountRequest("Currency key", "ACCOUNT", BigDecimal.ZERO, null, null, "USD"), "currency-key").get("id");
        ResponseStatusException changedCurrency = assertThrows(ResponseStatusException.class, () -> bank.create(
            new BankController.AccountRequest("Currency key", "ACCOUNT", BigDecimal.ZERO), "currency-key"));
        assertEquals(409, changedCurrency.getStatusCode().value());
        assertEquals("USD", bank.account(usdId).get("currency"));

        UUID source = (UUID) bank.create(new BankController.AccountRequest("Replay source", "ACCOUNT", BigDecimal.ZERO), "replay-source").get("id");
        UUID destination = (UUID) bank.create(new BankController.AccountRequest("Replay destination", "ACCOUNT", BigDecimal.ZERO), "replay-destination").get("id");
        UUID brlDepositAccount = (UUID) bank.create(new BankController.AccountRequest("Replay BRL deposit", "ACCOUNT", BigDecimal.ZERO), "replay-deposit-account").get("id");
        UUID oldDepositId = UUID.randomUUID();
        database.update("UPDATE accounts SET balance=100.00 WHERE id=?", brlDepositAccount);
        database.update("INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES (?,NULL,?,100,'DEMO_DEPOSIT',?,'BRL')",
            oldDepositId, brlDepositAccount, owner);
        String oldDepositCanonical = "POST /api/v1/demo/deposits|" + brlDepositAccount + "|100.00";
        database.update("INSERT INTO requests(actor_id,key,canonical_request,status,response_json,operation_id) VALUES (?,?,?,201,?::jsonb,?)",
            owner, "old-brl-deposit", oldDepositCanonical,
            "{\"id\":\"" + oldDepositId + "\",\"amount\":100.00,\"kind\":\"DEMO_DEPOSIT\",\"status\":\"COMPLETED\"}", oldDepositId);
        Map<String,Object> oldDepositReplay = deposits.deposit(new DemoDepositController.DepositRequest(brlDepositAccount, new BigDecimal("100.00")), "old-brl-deposit");
        assertEquals(oldDepositId, UUID.fromString(String.valueOf(oldDepositReplay.get("id"))));
        assertEquals(new BigDecimal("100.00"), bank.account(brlDepositAccount).get("balance"));
        assertEquals(1, database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency='BRL' AND kind='DEMO_DEPOSIT'", Integer.class, owner));
        UUID operation = UUID.randomUUID();
        String transferCanonical = "POST /api/v1/transfers|" + source + "|" + destination + "|10.00|false";
        database.update("INSERT INTO requests(actor_id,key,canonical_request,status,response_json,operation_id) VALUES (?,?,?,201,?::jsonb,?)",
            owner, "old-transfer-key", transferCanonical, "{\"id\":\"" + operation + "\",\"status\":\"COMPLETED\"}", operation);
        Map<String,Object> transferReplay = bank.transfer(new BankController.TransferRequest(source, destination, new BigDecimal("10.00"), false), "old-transfer-key");
        assertEquals(operation, UUID.fromString(String.valueOf(transferReplay.get("id"))));
        assertEquals(0, database.queryForObject("SELECT count(*) FROM transfers WHERE id=?", Integer.class, operation));
    }

    @Test void failedUsdDepositRollsBackBalanceJournalAndIdempotencyKey() {
        UUID usd = (UUID) bank.create(new BankController.AccountRequest("Rollback USD", "ACCOUNT", BigDecimal.ZERO, null, null, "USD"), "rollback-usd-account").get("id");
        String suffix = UUID.randomUUID().toString().replace("-", "");
        String function = "sn_fail_usd_deposit_" + suffix;
        String trigger = "sn_fail_usd_deposit_trigger_" + suffix;
        database.execute("CREATE FUNCTION " + function + "() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN RAISE EXCEPTION 'synthetic deposit rollback'; END $$");
        database.execute("CREATE TRIGGER " + trigger + " BEFORE INSERT ON transfers FOR EACH ROW WHEN (NEW.kind='DEMO_DEPOSIT' AND NEW.currency='USD') EXECUTE FUNCTION " + function + "()");
        try {
            assertThrows(DataAccessException.class, () -> deposits.deposit(
                new DemoDepositController.DepositRequest(usd, new BigDecimal("25.00")), "rollback-usd-deposit"));
            assertEquals(new BigDecimal("0.00"), bank.account(usd).get("balance"));
            assertEquals(0, database.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency='USD' AND kind='DEMO_DEPOSIT'", Integer.class, owner));
            assertEquals(0, database.queryForObject("SELECT count(*) FROM requests WHERE actor_id=? AND key='rollback-usd-deposit'", Integer.class, owner));
        } finally {
            database.execute("DROP TRIGGER IF EXISTS " + trigger + " ON transfers");
            database.execute("DROP FUNCTION IF EXISTS " + function + "()");
        }
        Map<String,Object> successfulRetry = deposits.deposit(new DemoDepositController.DepositRequest(usd, new BigDecimal("25.00")), "rollback-usd-deposit");
        assertEquals("USD", successfulRetry.get("currency"));
        assertEquals(new BigDecimal("25.00"), bank.account(usd).get("balance"));
    }
}
