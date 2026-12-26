package br.com.patarolucas.conciliador;

import static org.junit.jupiter.api.Assertions.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.server.ResponseStatusException;

@SpringBootTest
class ConcurrencyTest {
  @Autowired BankController bank; @Autowired JdbcTemplate db;
  UUID owner, source, left, right; String login;
  @BeforeEach void setup() {
    owner=UUID.randomUUID(); login="concurrency-"+owner;
    db.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)",owner,login,"unused");
    source=account("Source"); left=account("Left"); right=account("Right");
    db.update("UPDATE accounts SET balance=100.00 WHERE id=?",source);
  }
  UUID account(String name) {
    UUID id=UUID.randomUUID();
    db.update("INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES (?,?,'ACCOUNT',0,?,'BRL','ACTIVE')",id,name,owner);
    return id;
  }
  @AfterEach void cleanup() {
    db.update("DELETE FROM requests WHERE actor_id=?",owner); db.update("DELETE FROM transfers WHERE actor_id=?",owner);
    db.update("DELETE FROM accounts WHERE owner_id=?",owner); db.update("DELETE FROM users WHERE id=?",owner);
    SecurityContextHolder.clearContext();
  }
  @Test void onlyOneConcurrentEightyDebitSucceedsAtBothIsolationLevels() throws Exception {
    for (boolean serializable : new boolean[]{false,true}) {
      if (serializable) {
        db.update("DELETE FROM requests WHERE actor_id=?",owner);
        db.update("DELETE FROM transfers WHERE actor_id=?",owner);
        db.update("UPDATE accounts SET balance=0.00 WHERE id IN (?,?)",left,right);
        db.update("UPDATE accounts SET balance=100.00 WHERE id=?",source);
      }
      CyclicBarrier start=new CyclicBarrier(2); ExecutorService pool=Executors.newFixedThreadPool(2);
      try {
        Future<Integer> a=pool.submit(transfer(start,left,serializable,"left-"+serializable));
        Future<Integer> b=pool.submit(transfer(start,right,serializable,"right-"+serializable));
        int first=a.get(10,TimeUnit.SECONDS), second=b.get(10,TimeUnit.SECONDS);
        assertEquals(1,(first==201?1:0)+(second==201?1:0));
        assertEquals(1,(first==409?1:0)+(second==409?1:0));
        assertEquals(new BigDecimal("20.00"),db.queryForObject("SELECT balance FROM accounts WHERE id=?",BigDecimal.class,source));
        assertEquals(1,db.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=?",Integer.class,owner));
      } finally { pool.shutdownNow(); }
    }
  }
  Callable<Integer> transfer(CyclicBarrier start,UUID destination,boolean serializable,String key) {
    return () -> {
      var context=SecurityContextHolder.createEmptyContext();
      context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(login,"unused",List.of()));
      SecurityContextHolder.setContext(context);
      start.await();
      try { bank.transfer(new BankController.TransferRequest(source,destination,new BigDecimal("80.00"),serializable),key); return 201; }
      catch (ResponseStatusException exception) { return exception.getStatusCode().value(); }
      finally { SecurityContextHolder.clearContext(); }
    };
  }
}
