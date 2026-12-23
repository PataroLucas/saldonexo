# SaldoNexo

Protótipo bancário acadêmico em Java 17 e Spring Boot. Contas e caixinhas são registros com saldo em PostgreSQL; transferências registram débito, crédito e histórico em uma única transação de banco.
O protótipo usa valores decimais, valida operações inválidas e saldo insuficiente, bloqueios de linha ordenados e isolamento READ COMMITTED ou SERIALIZABLE. Conflitos de serialização retornam HTTP 409.
Não utiliza dinheiro real. Autenticação, autorização e integração com sistemas bancários externos são futuras evoluções; execute apenas localmente.

## Executar

```bash
docker compose up -d --wait
mvn test
mvn spring-boot:run
```

Swagger UI: http://localhost:8080/swagger-ui.html
OpenAPI: http://localhost:8080/v3/api-docs
Health e métricas: /actuator/health e /actuator/metrics.

Crie contas com POST /api/v1/accounts: {"name":"Conta","type":"ACCOUNT","initialBalance":100.00}.
Para uma caixinha use type POCKET. Transfira com POST /api/v1/transfers:
{"source":"UUID","destination":"UUID","amount":20.00,"serializable":true}.
GET /api/v1/accounts/{id} consulta saldo e GET /api/v1/accounts/{id}/transactions consulta histórico.
A escolha serializable=false usa READ COMMITTED com bloqueio de linhas; true usa SERIALIZABLE.
O teste de integração verifica os dois modos, saldo insuficiente e histórico consistente.
