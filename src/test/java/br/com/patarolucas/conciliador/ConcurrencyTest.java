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

@SpringBootTest(properties = {
    "spring.profiles.active=demo", "local.registration.enabled=false",
    "DEMO_ANA_PASSWORD=test-password-ana-123", "DEMO_BETO_PASSWORD=test-password-beto-123"
})
class ConcurrencyTest {
  @Autowired BankController bank; @Autowired JdbcTemplate db;
  @Autowired DemoDepositController deposits;
  UUID owner, source, left, right; String login;
  UUID depositOwner; String depositLogin;
  @BeforeEach void setup() {
    owner=UUID.randomUUID(); login="concurrency-"+owner;
    db.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)",owner,login,"unused");
    source=account("Source"); left=account("Left"); right=account("Right");
    db.update("UPDATE accounts SET balance=100.00 WHERE id=?",source);
  }
  UUID account(String name) {
    return account(name,"BRL");
  }
  UUID account(String name,String currency) {
    UUID id=UUID.randomUUID();
    db.update("INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES (?,?,'ACCOUNT',0,?,?, 'ACTIVE')",id,name,owner,currency);
    return id;
  }
  @AfterEach void cleanup() {
    db.update("DELETE FROM requests WHERE actor_id=?",owner); db.update("DELETE FROM transfers WHERE actor_id=?",owner);
    db.update("DELETE FROM accounts WHERE owner_id=?",owner); db.update("DELETE FROM users WHERE id=?",owner);
    if (depositOwner != null) {
      db.update("DELETE FROM requests WHERE actor_id=?",depositOwner); db.update("DELETE FROM transfers WHERE actor_id=?",depositOwner);
      db.update("DELETE FROM accounts WHERE owner_id=?",depositOwner); db.update("DELETE FROM users WHERE id=?",depositOwner);
    }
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
  @Test void usdConcurrentDebitsKeepCurrencyAndJournalConsistent() throws Exception {
    UUID usdSource=account("USD source","USD"), usdLeft=account("USD left","USD"), usdRight=account("USD right","USD");
    db.update("UPDATE accounts SET balance=100.00 WHERE id=?",usdSource);
    CyclicBarrier start=new CyclicBarrier(2); ExecutorService pool=Executors.newFixedThreadPool(2);
    try {
      Future<Integer> a=pool.submit(transfer(start,usdSource,usdLeft,false,"usd-left"));
      Future<Integer> b=pool.submit(transfer(start,usdSource,usdRight,false,"usd-right"));
      int first=a.get(10,TimeUnit.SECONDS), second=b.get(10,TimeUnit.SECONDS);
      assertEquals(1,(first==201?1:0)+(second==201?1:0));
      assertEquals(1,(first==409?1:0)+(second==409?1:0));
      assertEquals(new BigDecimal("20.00"),db.queryForObject("SELECT balance FROM accounts WHERE id=?",BigDecimal.class,usdSource));
      assertEquals(1,db.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency='USD'",Integer.class,owner));
    } finally { pool.shutdownNow(); }
  }
  @Test void depositsAreConcurrentOncePerCurrencyAndIndependentAcrossCurrencies() throws Exception {
    UUID brl=account("Deposit BRL","BRL"), usd=account("Deposit USD","USD");
    CyclicBarrier crossCurrencyStart=new CyclicBarrier(2); ExecutorService pool=Executors.newFixedThreadPool(2);
    try {
      Future<Integer> brlResult=pool.submit(deposit(crossCurrencyStart,login,brl,"deposit-brl"));
      Future<Integer> usdResult=pool.submit(deposit(crossCurrencyStart,login,usd,"deposit-usd"));
      assertEquals(201,brlResult.get(10,TimeUnit.SECONDS));
      assertEquals(201,usdResult.get(10,TimeUnit.SECONDS));
      assertEquals(2,db.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND kind='DEMO_DEPOSIT'",Integer.class,owner));

      depositOwner=UUID.randomUUID(); depositLogin="deposit-concurrency-"+depositOwner;
      db.update("INSERT INTO users(id,login,password_hash) VALUES (?,?,?)",depositOwner,depositLogin,"unused");
      UUID concurrentUsd=UUID.randomUUID();
      db.update("INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES (?,?,'ACCOUNT',0,?,'USD','ACTIVE')",concurrentUsd,"Concurrent USD",depositOwner);
      CyclicBarrier sameCurrencyStart=new CyclicBarrier(2);
      Future<Integer> first=pool.submit(deposit(sameCurrencyStart,depositLogin,concurrentUsd,"same-usd-1"));
      Future<Integer> second=pool.submit(deposit(sameCurrencyStart,depositLogin,concurrentUsd,"same-usd-2"));
      int a=first.get(10,TimeUnit.SECONDS), b=second.get(10,TimeUnit.SECONDS);
      assertEquals(1,(a==201?1:0)+(b==201?1:0));
      assertEquals(1,(a==409?1:0)+(b==409?1:0));
      assertEquals(1,db.queryForObject("SELECT count(*) FROM transfers WHERE actor_id=? AND currency='USD' AND kind='DEMO_DEPOSIT'",Integer.class,depositOwner));
    } finally {
      pool.shutdownNow();
      assertTrue(pool.awaitTermination(10, TimeUnit.SECONDS), "Deposit workers must stop before database cleanup");
    }
  }
  Callable<Integer> deposit(CyclicBarrier start,String actorLogin,UUID destination,String key) {
    return () -> {
      var context=SecurityContextHolder.createEmptyContext();
      context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(actorLogin,"unused",List.of()));
      SecurityContextHolder.setContext(context);
      start.await();
      try { deposits.deposit(new DemoDepositController.DepositRequest(destination,new BigDecimal("25.00")),key); return 201; }
      catch (ResponseStatusException exception) { return exception.getStatusCode().value(); }
      finally { SecurityContextHolder.clearContext(); }
    };
  }
  Callable<Integer> transfer(CyclicBarrier start,UUID destination,boolean serializable,String key) {
    return transfer(start,source,destination,serializable,key);
  }
  Callable<Integer> transfer(CyclicBarrier start,UUID from,UUID destination,boolean serializable,String key) {
    return () -> {
      var context=SecurityContextHolder.createEmptyContext();
      context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(login,"unused",List.of()));
      SecurityContextHolder.setContext(context);
      start.await();
      try { bank.transfer(new BankController.TransferRequest(from,destination,new BigDecimal("80.00"),serializable),key); return 201; }
      catch (ResponseStatusException exception) { return exception.getStatusCode().value(); }
      finally { SecurityContextHolder.clearContext(); }
    };
  }
}
