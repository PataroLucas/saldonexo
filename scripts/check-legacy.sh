#!/usr/bin/env bash
# Test only the packaged application against a fresh, isolated PostgreSQL server.
set -euo pipefail
umask 077
cd "$(dirname "$0")/.."
jar=target/saldonexo-0.0.1-SNAPSHOT.jar
[[ -f "$jar" ]] || { echo 'Run mvn verify first.' >&2; exit 1; }
[[ -z ${DOCKER_HOST:-} && $(docker context inspect --format '{{.Endpoints.docker.Host}}') == unix://* ]] || exit 1
export POSTGRES_PASSWORD="$(openssl rand -hex 24)"
pg=$(docker run --rm --pull=never -d --tmpfs /var/lib/postgresql/data -p 127.0.0.1::5432 \
    -e POSTGRES_USER=app -e POSTGRES_PASSWORD -e POSTGRES_DB=legacy_test postgres:17-alpine)
pid=""
stop_legacy_app() {
  if [[ -n "$pid" ]]; then
    kill "$pid" 2>/dev/null || true
    wait "$pid" 2>/dev/null || true
    pid=""
  fi
}
trap 'stop_legacy_app; docker stop -t 3 "$pg" >/dev/null' EXIT
bind=$(docker port "$pg" 5432/tcp)
[[ $bind =~ ^127\.0\.0\.1:([0-9]+)$ ]]
export DATABASE_URL="jdbc:postgresql://127.0.0.1:${BASH_REMATCH[1]}/legacy_test"
export DATABASE_USER=app DATABASE_PASSWORD="$POSTGRES_PASSWORD"
for _ in {1..40}; do
  if docker exec "$pg" pg_isready -h 127.0.0.1 -U app -d legacy_test >/dev/null; then break; fi
  sleep 1
done
legacy_sql() { docker exec -i "$pg" psql -XAt -v ON_ERROR_STOP=1 -U app -d legacy_test "$@"; }
legacy_sql < src/main/resources/db/migration/V1__legacy_schema.sql
legacy_sql <<'SQL'
INSERT INTO accounts VALUES
 ('10000000-0000-0000-0000-000000000001','A','ACCOUNT',75),
 ('10000000-0000-0000-0000-000000000002','B','POCKET',25);
INSERT INTO transfers(id,source,destination,amount) VALUES
 ('20000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000001','10000000-0000-0000-0000-000000000002',25);
SQL
legacy_sql < src/main/resources/db/migration/V2__ownership.sql
legacy_sql < src/main/resources/db/migration/V3__requests.sql
legacy_sql < src/main/resources/db/migration/V4__currency.sql
legacy_sql <<'SQL'
CREATE TABLE schema_migrations (version INTEGER PRIMARY KEY, installed_at TIMESTAMPTZ NOT NULL DEFAULT now());
INSERT INTO schema_migrations(version) VALUES (1),(2),(3),(4);
INSERT INTO users(id,login,password_hash) VALUES
 ('30000000-0000-0000-0000-000000000001','legacy-demo-owner','synthetic-test-hash');
INSERT INTO accounts(id,name,type,balance,owner_id,currency,state) VALUES
 ('10000000-0000-0000-0000-000000000003','Existing BRL','ACCOUNT',100,'30000000-0000-0000-0000-000000000001','BRL','ACTIVE');
INSERT INTO transfers(id,source,destination,amount,kind,actor_id,currency) VALUES
 ('20000000-0000-0000-0000-000000000002',NULL,'10000000-0000-0000-0000-000000000003',100,'DEMO_DEPOSIT','30000000-0000-0000-0000-000000000001','BRL');
SQL
legacy_rows() {
  legacy_sql -c 'SELECT id,name,type,balance FROM accounts ORDER BY id' \
    -c 'SELECT id,source,destination,amount,created_at FROM transfers ORDER BY id'
}
before=$(legacy_rows)
unset SPRING_APPLICATION_JSON SPRING_PROFILES_ACTIVE
java -jar "$jar" --server.address=127.0.0.1 --server.port=0 --spring.main.banner-mode=off --logging.level.root=ERROR &
pid=$!
for _ in {1..60}; do
  kill -0 "$pid"
  if [[ $(legacy_sql -c "SELECT count(*) FROM schema_migrations" 2>/dev/null) == 5 ]]; then break; fi
  sleep 1
done
[[ $(legacy_sql -c "SELECT count(*) FROM schema_migrations") == 5 ]]
stop_legacy_app
[[ $(legacy_rows) == "$before" ]]
[[ $(legacy_sql -c "SELECT count(*) FROM accounts WHERE state='LEGACY' AND owner_id IS NULL AND parent_id IS NULL") == 2 ]]
[[ $(legacy_sql -c "SELECT count(*) FROM transfers WHERE kind='LEGACY' AND actor_id IS NULL") == 1 ]]
[[ $(legacy_sql -c "SELECT count(*) FROM accounts WHERE state='LEGACY' AND currency IS NULL") == 2 ]]
[[ $(legacy_sql -c "SELECT count(*) FROM transfers WHERE kind='LEGACY' AND currency IS NULL") == 1 ]]
[[ $(legacy_sql -c "SELECT count(*) FROM users") == 1 ]]
[[ $(legacy_sql -c "SELECT count(*) FROM transfers WHERE id='20000000-0000-0000-0000-000000000002' AND kind='DEMO_DEPOSIT' AND currency='BRL' AND amount=100") == 1 ]]
echo "Legacy migration OK"
