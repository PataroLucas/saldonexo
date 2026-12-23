package br.com.patarolucas.conciliador;

import java.math.BigDecimal;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
class BankIntegrationTest {
    @Autowired BankController bank;
    @Test void transfersAndRollback() {
        UUID a = (UUID) bank.create(new BankController.AccountRequest("Conta", "ACCOUNT", new BigDecimal("100.00"))).get("id");
        UUID b = (UUID) bank.create(new BankController.AccountRequest("Reserva", "POCKET", BigDecimal.ZERO)).get("id");
        for (boolean serializable : new boolean[]{false,true}) {
            bank.transfer(new BankController.TransferRequest(a,b,new BigDecimal("25.00"),serializable));
        }
        assertThrows(ResponseStatusException.class, () -> bank.transfer(new BankController.TransferRequest(a,b,new BigDecimal("51.00"),false)));
        assertEquals(new BigDecimal("50.00"),bank.account(a).get("balance"));
        assertEquals(new BigDecimal("50.00"),bank.account(b).get("balance"));
        assertEquals(2,bank.history(a).size());
    }
}
