package br.com.patarolucas.conciliador;

import java.math.BigDecimal;
import java.util.UUID;
import java.util.List;
import org.springframework.jdbc.core.JdbcTemplate;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class BankIntegrationTest {
    @Autowired BankController bank;
    @Autowired JdbcTemplate database;
    @Autowired SchemaMigrations migrations;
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
}
