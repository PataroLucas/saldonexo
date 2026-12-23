# SaldoNexo

[![Java CI](https://github.com/PataroLucas/saldonexo/actions/workflows/ci.yml/badge.svg)](https://github.com/PataroLucas/saldonexo/actions/workflows/ci.yml)

Protótipo bancário em Java 17 e Spring Boot, criado para estudar consistência de dados, isolamento de transações e movimentações financeiras entre contas e caixinhas.

**Java 17 · Spring Boot · PostgreSQL 17 · JDBC · Docker Compose · Swagger/OpenAPI · JUnit 5**

## Como funciona

O SaldoNexo mantém o saldo de cada conta no PostgreSQL. Uma transferência de R$ 25,00 entre uma conta e uma caixinha, por exemplo, executa o débito, o crédito e a gravação do histórico dentro da mesma transação de banco.

![Modelo visual de uma transferência atômica entre uma conta e uma caixinha](docs/transferencia.svg)

O total de R$ 100,00 é preservado. Uma tentativa de movimentação sem saldo ou uma falha durante a transação provoca rollback, mantendo o estado anterior.

## Arquitetura

O servidor Spring Boot roda na máquina local e se conecta ao PostgreSQL executado em Docker. O volume do Compose preserva os dados após uma parada e reinicialização do container.

```mermaid
flowchart TB
    client["Cliente HTTP / curl"]
    subgraph app["Aplicação Java · Spring Boot"]
        direction TB
        swagger["Swagger UI / OpenAPI"]
        api["BankController · REST API"]
        tx["TransactionTemplate · isolamento"]
        jdbc["JdbcTemplate · acesso SQL"]
        actuator["Actuator · health e métricas"]
        swagger -->|"Testar endpoints"| api
        api -->|"Transferências"| tx
        api -->|"Contas e histórico"| jdbc
        tx -->|"Operações na transação"| jdbc
    end
    subgraph compose["Docker Compose"]
        db[("PostgreSQL 17")]
        volume[("Volume persistente")]
        db --- volume
    end
    client -->|"HTTP / JSON"| api
    client --> swagger
    client --> actuator
    jdbc -->|"JDBC"| db
    actuator -.->|"Verifica a conexão"| db
```

| Componente | Responsabilidade |
| --- | --- |
| REST API | Receber requisições, validar entradas, criar contas e consultar saldos e histórico |
| TransactionTemplate | Delimitar a transação e selecionar o nível de isolamento |
| JdbcTemplate | Executar SQL parametrizado e atualizar os registros |
| PostgreSQL | Persistir contas e transferências, aplicar restrições e controlar bloqueios |
| Swagger e Actuator | Documentar a API e expor informações de saúde e métricas |

## Modelagem de dados

Contas e caixinhas compartilham a entidade `accounts`. O campo `type` diferencia os tipos `ACCOUNT` e `POCKET`. Cada transferência referencia uma conta de origem e uma de destino, ambas existentes.

```mermaid
erDiagram
    ACCOUNTS ||--o{ TRANSFERS : origina
    ACCOUNTS ||--o{ TRANSFERS : recebe

    ACCOUNTS {
        uuid id PK
        text name
        text type "ACCOUNT ou POCKET"
        numeric balance "NUMERIC(18,2), saldo >= 0"
    }
    TRANSFERS {
        uuid id PK
        uuid source FK "Conta de origem"
        uuid destination FK "Conta de destino"
        numeric amount "NUMERIC(18,2), valor > 0"
        timestamptz created_at
    }
```

- Valores monetários usam `BigDecimal` no Java e `NUMERIC(18,2)` no PostgreSQL, com duas casas decimais
- O banco impõe saldo não negativo, valor positivo e origem diferente do destino
- Índices compostos em `(source, created_at)` e `(destination, created_at)` apoiam consultas de histórico
- As caixinhas são contas de reserva no protótipo. Vínculo de titularidade e moedas distintas ficam para evolução

Veja o [esquema SQL](src/main/resources/schema.sql).

## Fluxo de uma transferência

```mermaid
sequenceDiagram
    actor C as Cliente
    participant API as BankController
    participant TX as TransactionTemplate
    participant DB as PostgreSQL

    C->>API: POST /api/v1/transfers
    API->>API: Validar valor e IDs
    alt Entrada inválida
        API-->>C: HTTP 400
    else Entrada válida
        API->>TX: Executar com isolamento escolhido
        TX->>DB: BEGIN
        TX->>DB: SELECT contas FOR UPDATE, por ID
        alt Conta inexistente
            TX->>DB: ROLLBACK
            API-->>C: HTTP 404
        else Contas existentes
            TX->>DB: UPDATE débito se saldo suficiente
            alt Nenhuma linha debitada
                TX->>DB: ROLLBACK
                API-->>C: HTTP 409
            else Débito aplicado
                TX->>DB: UPDATE crédito no destino
                TX->>DB: INSERT histórico de transferência
                TX->>DB: COMMIT
                TX-->>API: ID e status COMPLETED
                API-->>C: HTTP 201
            end
        end
        Note over TX,DB: Exceção provoca rollback.<br/>Conflito de serialização tratado: HTTP 409.
    end
```

As contas são bloqueadas por ID em uma ordem determinística com `SELECT ... ORDER BY id FOR UPDATE`, reduzindo o risco de deadlocks quando duas transferências envolvem as mesmas contas. O débito possui uma condição adicional de saldo suficiente.

| Modo | Configuração | Comportamento |
| --- | --- | --- |
| Read Committed | `serializable: false` | Bloqueio das linhas envolvidas, débito condicional e atomicidade |
| Serializable | `serializable: true` | Isolamento serializável do PostgreSQL, com possibilidade de conflito entre transações concorrentes |

## Executar localmente

Pré-requisitos: Java 17+, Maven e Docker com Compose.

```bash
docker compose up -d --wait
mvn test
mvn spring-boot:run
```

| Recurso | Endereço |
| --- | --- |
| Swagger UI | [localhost:8080/swagger-ui.html](http://localhost:8080/swagger-ui.html) |
| OpenAPI JSON | [localhost:8080/v3/api-docs](http://localhost:8080/v3/api-docs) |
| Health check | [localhost:8080/actuator/health](http://localhost:8080/actuator/health) |
| Métricas | [localhost:8080/actuator/metrics](http://localhost:8080/actuator/metrics) |

O PostgreSQL fica disponível em `127.0.0.1:5433`. Configure `DATABASE_URL`, `DATABASE_USER` e `DATABASE_PASSWORD` para usar outra instância.

## Exemplo prático da API

Com o servidor em execução, crie uma conta com saldo inicial e uma caixinha. Os comandos usam `jq` para extrair os IDs retornados.

```bash
CONTA=$(curl -fsS -X POST http://localhost:8080/api/v1/accounts \
  -H 'Content-Type: application/json' \
  -d '{"name":"Conta","type":"ACCOUNT","initialBalance":100.00}' | jq -r .id)

CAIXINHA=$(curl -fsS -X POST http://localhost:8080/api/v1/accounts \
  -H 'Content-Type: application/json' \
  -d '{"name":"Reserva","type":"POCKET","initialBalance":0.00}' | jq -r .id)

curl -fsS -X POST http://localhost:8080/api/v1/transfers \
  -H 'Content-Type: application/json' \
  -d "{\"source\":\"$CONTA\",\"destination\":\"$CAIXINHA\",\"amount\":25.00,\"serializable\":true}"
```

Consulte o saldo de cada conta e o histórico após o commit.

```bash
curl -fsS "http://localhost:8080/api/v1/accounts/$CONTA"
curl -fsS "http://localhost:8080/api/v1/accounts/$CAIXINHA"
curl -fsS "http://localhost:8080/api/v1/accounts/$CONTA/transactions"
```

| Conta | Antes | Depois |
| --- | ---: | ---: |
| Conta de origem | R$ 100,00 | R$ 75,00 |
| Caixinha | R$ 0,00 | R$ 25,00 |
| Total | R$ 100,00 | R$ 100,00 |

### Endpoints

| Método | Rota | Operação |
| --- | --- | --- |
| POST | `/api/v1/accounts` | Criar conta ou caixinha |
| GET | `/api/v1/accounts/{id}` | Consultar saldo |
| POST | `/api/v1/transfers` | Transferir entre contas |
| GET | `/api/v1/accounts/{id}/transactions` | Consultar histórico |

## Testes e integração contínua

O [teste de integração](src/test/java/br/com/patarolucas/conciliador/BankIntegrationTest.java) cria contas com saldo total de R$ 100,00, executa duas transferências de R$ 25,00, uma em cada nível de isolamento, e rejeita uma tentativa de débito de R$ 51,00. Ao final, verifica os saldos de R$ 50,00 em ambas as contas e os dois registros de histórico.

O [GitHub Actions](https://github.com/PataroLucas/saldonexo/actions) sobe o PostgreSQL via Docker Compose e executa `mvn verify` a cada push e pull request.

## Escopo do protótipo

Projeto acadêmico com dados fictícios, destinado à execução local. Autenticação, autorização, titularidade das contas e integração com sistemas bancários externos estão previstas para etapas futuras. Nenhuma operação movimenta dinheiro real.
