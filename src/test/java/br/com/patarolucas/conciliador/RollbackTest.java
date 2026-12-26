package br.com.patarolucas.conciliador;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

@SpringBootTest
class RollbackTest {
  @Autowired BankController bank; @Autowired JdbcTemplate db;
  UUID owner, source, destination; String login; String trigger="sn_fail_credit_"+UUID.randomUUID().toString().replace("-","");
  @BeforeEach void setup() {
    owner=UUID.randomUUID(); login="rollback-"+owner;
    db.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)",owner,login,"unused");
    source=account("Source",new BigDecimal("100.00")); destination=account("Destination",BigDecimal.ZERO);
    var context=SecurityContextHolder.createEmptyContext();
    context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(login,"unused",List.of()));
    SecurityContextHolder.setContext(context);
  }
  UUID account(String name,BigDecimal balance) {
    UUID id=UUID.randomUUID();
    db.update("INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES (?,?,'ACCOUNT',?,?,'BRL','ACTIVE')",id,name,balance,owner);
    return id;
  }
  @AfterEach void cleanup() {
    db.execute("DROP TRIGGER IF EXISTS "+trigger+" ON accounts");
    db.execute("DROP FUNCTION IF EXISTS "+trigger+"()");
    db.update("DELETE FROM requests WHERE actor_id=?",owner); db.update("DELETE FROM transfers WHERE actor_id=?",owner);
    db.update("DELETE FROM accounts WHERE owner_id=?",owner); db.update("DELETE FROM users WHERE id=?",owner);
    SecurityContextHolder.clearContext();
  }
  @Test void failedCreditRollsBackDebitLedgerAndIdempotencyKey() {
    db.execute("CREATE FUNCTION "+trigger+"() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN IF NEW.id='"+destination+"' AND NEW.balance>OLD.balance THEN RAISE EXCEPTION 'forced credit failure'; END IF; RETURN NEW; END $$");
    db.execute("CREATE TRIGGER "+trigger+" BEFORE UPDATE ON accounts FOR EACH ROW EXECUTE FUNCTION "+trigger+"()");
    var request=new BankController.TransferRequest(source,destination,new BigDecimal("25.00"),false);
    assertThrows(RuntimeException.class,()->bank.transfer(request,"retry-after-rollback"));
    assertEquals(new BigDecimal("100.00"),db.queryForObject("SELECT balance FROM accounts WHERE id=?",BigDecimal.class,source));
    assertEquals(BigDecimal.ZERO.setScale(2),db.queryForObject("SELECT balance FROM accounts WHERE id=?",BigDecimal.class,destination));
    assertEquals(0,db.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=?",Integer.class,owner));
    assertEquals(0,db.queryForObject("SELECT count(*) FROM requests WHERE actor_id=?",Integer.class,owner));
    db.execute("DROP TRIGGER "+trigger+" ON accounts"); db.execute("DROP FUNCTION "+trigger+"()");
    bank.transfer(request,"retry-after-rollback");
    assertEquals(new BigDecimal("75.00"),db.queryForObject("SELECT balance FROM accounts WHERE id=?",BigDecimal.class,source));
    assertEquals(1,db.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=?",Integer.class,owner));
  }
}
