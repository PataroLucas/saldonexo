# SaldoNexo

[![Java CI](https://github.com/PataroLucas/saldonexo/actions/workflows/ci.yml/badge.svg)](https://github.com/PataroLucas/saldonexo/actions/workflows/ci.yml)

Protótipo bancário em Java 17 e Spring Boot, criado para estudar consistência de dados, isolamento de transações e movimentações financeiras entre contas e caixinhas.

**Java 17 · Spring Boot · PostgreSQL 17 · JDBC · Docker Compose · Swagger/OpenAPI · JUnit 5**

## Como funciona

O SaldoNexo mantém saldos e diário imutável no PostgreSQL. O perfil `demo` provisiona Ana e Beto com senhas definidas no ambiente; cada titular só consulta suas próprias contas. Reserva, resgate e transferência executam débito, crédito, diário e chave idempotente na mesma transação.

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
        api["BankController · titular autenticado"]
        tx["TransactionTemplate · isolamento"]
        jdbc["JdbcTemplate · acesso SQL"]
        actuator["Actuator · health público mínimo"]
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

Contas e caixinhas compartilham `accounts`; a tabela `users` define os titulares. Contas antigas são marcadas `LEGACY` e ficam invisíveis à API. A migração não atribui dono nem registra depósitos fictícios para saldos legados.

```mermaid
erDiagram
    USERS ||--o{ ACCOUNTS : possui
    ACCOUNTS ||--o{ ACCOUNTS : reserva
    ACCOUNTS ||--o{ TRANSFERS : origina
    ACCOUNTS ||--o{ TRANSFERS : recebe

    USERS {
        uuid id PK
        text login UK
        text password_hash
    }

    ACCOUNTS {
        uuid id PK
        text name
        text type "ACCOUNT ou POCKET"
        numeric balance "NUMERIC(18,2), saldo >= 0"
        char currency "BRL ou USD para ACTIVE; NULL para LEGACY"
        uuid owner_id FK "Nulo somente em LEGACY"
        uuid parent_id FK "ACCOUNT proprietária da POCKET"
        numeric goal "Meta informativa"
        text state "LEGACY ou ACTIVE"
    }
    TRANSFERS {
        uuid id PK
        uuid source FK "Conta de origem"
        uuid destination FK "Conta de destino"
        numeric amount "NUMERIC(18,2), valor > 0"
        text kind "DEMO_DEPOSIT, RESERVE, REDEEM, TRANSFER ou LEGACY"
        uuid actor_id FK
        timestamptz created_at
    }
```

- Valores monetários usam `BigDecimal` no Java e `NUMERIC(18,2)` no PostgreSQL, com duas casas decimais
- O banco impõe saldo não negativo, valor positivo e origem diferente do destino
- Índices compostos em `(source, created_at)` e `(destination, created_at)` apoiam consultas de histórico
- A moeda padrão para contas novas é BRL. `DEMO_DEPOSIT` é fictício, único por titular e moeda: R$ 100,00 em BRL e USD 100,00 em USD.
- Contas novas aceitam BRL (padrão) ou USD, ambas com duas casas. Caixinhas herdam a moeda da conta principal; moedas diferentes não podem ser transferidas ou reservadas entre si. Não existe câmbio. O depósito demo aceita a moeda da conta principal e tem teto nominal de 100 unidades nessa moeda.
- Todo POST de criação ou movimento exige `Idempotency-Key`; repetir payload e chave devolve o resultado original.
- HTTP Basic usa hashes BCrypt. CSRF vale para escritas, inclusive com Basic no browser; obtenha o token em `/api/v1/csrf`.

Veja as [migrações SQL versionadas](src/main/resources/db/migration). Bancos legados só recebem baseline quando as tabelas e colunas esperadas são compatíveis.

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

Use Java 17+, Maven, Docker com Compose, Bash, curl, jq e OpenSSL. Escolha uma porta livre em `SN_PG_PORT`. O exemplo cria um banco separado para os testes e mantém o servidor HTTP em loopback.

```bash
export COMPOSE_PROJECT_NAME=sn_demo_$$ SN_PG_PORT=15435
docker compose up -d --wait
docker compose exec -T postgres createdb -U app sn_test
export DATABASE_USER=app DATABASE_PASSWORD=local-dev
DATABASE_URL="jdbc:postgresql://127.0.0.1:$SN_PG_PORT/sn_test" mvn -B verify
export DATABASE_URL="jdbc:postgresql://127.0.0.1:$SN_PG_PORT/saldonexo"
export SPRING_PROFILES_ACTIVE=demo SERVER_ADDRESS=127.0.0.1 SERVER_PORT=18081
export SERVER_BASE="http://127.0.0.1:$SERVER_PORT"
export DEMO_ANA_PASSWORD="$(openssl rand -hex 16)" DEMO_BETO_PASSWORD="$(openssl rand -hex 16)"
java -jar target/saldonexo-0.0.1-SNAPSHOT.jar &
demo_pid=$!
```

| Recurso | Endereço |
| --- | --- |
| Swagger UI | [Documentação local](http://127.0.0.1:18081/swagger-ui/index.html) (Basic auth) |
| OpenAPI JSON | [Contrato local](http://127.0.0.1:18081/v3/api-docs) (Basic auth) |
| CSRF token | `/api/v1/csrf` (Basic auth) |
| Health check | [Saúde do serviço](http://127.0.0.1:18081/actuator/health) |
| Métricas | `/actuator/metrics` (Basic auth) |

O PostgreSQL fica disponível em `127.0.0.1:${SN_PG_PORT}`. Senhas demo são obrigatórias, nunca têm valor padrão e ficam persistidas somente como BCrypt. O provisionamento não troca senhas já gravadas.

O cadastro local é desligado por padrão. Para habilitá-lo, use somente o perfil demo, defina `LOCAL_REGISTRATION_ENABLED=true` e mantenha `SERVER_ADDRESS=127.0.0.1` (ou `::1`). Com a opção ligada, a aplicação falha ao iniciar se o bind não for loopback. `POST /api/v1/users` exige CSRF mesmo sem autenticação; obtenha cookie e token em `GET /api/v1/csrf`, envie o token no header indicado e cadastre `{"login":"carol","password":"uma-senha-com-12-caracteres"}`. Login é aparado e normalizado para minúsculas, aceita 3–32 caracteres ASCII (`a-z`, `0-9`, `.`, `_`, `-`), exceto `ana` e `beto`; senha aceita 12–72 bytes UTF-8. A resposta contém somente ID e login. Login já usado recebe conflito genérico. O cadastro não cria conta nem saldo; use HTTP Basic depois do cadastro.

## Exemplo prático da API

No mesmo terminal, aguarde o início da aplicação e confirme que o processo criado está ativo. O roteiro usa as duas senhas fictícias dessa sessão. O depósito é permitido uma única vez por titular. Execute a jornada em uma base vazia.

```bash
kill -0 "$demo_pid" && curl -q --noproxy '*' -fsS "$SERVER_BASE/actuator/health" && bash scripts/demo.sh
kill "$demo_pid"
unset DEMO_ANA_PASSWORD DEMO_BETO_PASSWORD
docker compose stop
```

### Endpoints

| Método | Rota | Operação |
| --- | --- | --- |
| POST | `/api/v1/accounts` | Criar conta ou caixinha |
| GET | `/api/v1/accounts/{id}` | Consultar saldo |
| POST | `/api/v1/demo/deposits` | Adicionar depósito fictício (perfil demo) |
| POST | `/api/v1/transfers` | Transferir entre contas |
| GET | `/api/v1/accounts/{id}/transactions?limit=20` | Consultar extrato paginado; cursor em `X-Next-Cursor` |

## Testes e integração contínua

Os testes com PostgreSQL descartável cobrem movimentações nos dois modos de isolamento, débito concorrente, falha entre débito e crédito, visibilidade de caixinhas e paginação com timestamps iguais. O roteiro HTTP verifica autenticação, CSRF, repetição de chaves e acesso entre titulares. Após depósito de 100, reserva de 25, resgate de 10 e envio de 30, Ana deve ter 55 livres e 15 reservados. Beto deve ter 30. Use apenas credenciais fictícias, sem publicar a aplicação ou encaminhar portas.

O [GitHub Actions](https://github.com/PataroLucas/saldonexo/actions) usa Java 17 e 21 e executa `mvn clean verify` com PostgreSQL descartável a cada push e pull request. A integração exige testes de cadastro, concorrência e rollback. O roteiro `scripts/check-legacy.sh` verifica a migração em outro banco descartável, comparando dados e saldos anteriores. Após os testes, a execução disponibiliza um JAR para cada versão de Java.

## Escopo do protótipo

Projeto acadêmico com dados fictícios, destinado à execução local. Nenhuma operação movimenta dinheiro real. O perfil demo não se destina à exposição pública.
