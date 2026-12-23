package br.com.patarolucas.conciliador.domain;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class PagamentoTest {

  @Test
  void rejeitaIdVazioNaConstrucao() {
    assertThrows(IllegalArgumentException.class, () -> new Pagamento(""));
  }

  @Test
  void aceitaIdValido() {
    Pagamento pagamento = new Pagamento("P-42");

    assertEquals("P-42", pagamento.id());
  }
}
