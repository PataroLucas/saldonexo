package br.com.patarolucas.conciliador.domain;

public record Pagamento(String id) {
  public Pagamento {
    if (id == null || id.isBlank()) {
      throw new IllegalArgumentException("O ID do pagamento não pode ser vazio.");
    }
    id = id.strip();
  }
}
