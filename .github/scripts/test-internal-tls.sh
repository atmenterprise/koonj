#!/usr/bin/env bash
# Starts the packaged stack with TLS for PostgreSQL and RabbitMQ and checks that every client uses it.
# Usage: KOONJ_VERSION=<tag> .github/scripts/test-internal-tls.sh <docker directory of an extracted deployment ZIP>
# The koonj-server and koonj-notification-worker images must already exist with that tag (default: test).
set -euo pipefail

docker_dir="$(cd "$1" && pwd)"
work="$(mktemp -d)"
sed -E "s/^([A-Z_]+)=CHANGE_ME[^ ]*.*/\1=ci-config-only/" "$docker_dir/.env.example" > "$work/env"
cat >> "$work/env" <<EOF
KOONJ_VERSION=${KOONJ_VERSION:-test}
KOONJ_PG_PORT=15432
KOONJ_KEYCLOAK_PORT=18180
KOONJ_INTERNAL_TLS_DIR=$work/certs
KOONJ_DATA_MOUNT=$work/data
EOF
mkdir "$work/data"
compose() {
  docker compose -p "koonj-internal-tls-test-$$" --env-file "$work/env" \
    -f "$docker_dir/docker-compose.yml" -f "$docker_dir/docker-compose.tls-internal.yml" "$@"
}
trap 'compose down -v >/dev/null 2>&1 || true; rm -rf "$work"' EXIT
die() { echo "FAIL: $*" >&2; exit 1; }
eventually() { # description, command...
  local what="$1"; shift
  for _ in $(seq 60); do "$@" && return; sleep 1; done
  compose logs --tail 40 >&2
  die "$what"
}

"$docker_dir/generate-dev-certs.sh" -d "$work/certs" >/dev/null
services=(postgres keycloak rabbitmq koonj-server koonj-transfer-worker koonj-notification-worker)
compose up -d --no-build --wait "${services[@]}" || { compose logs --tail 60 >&2; die "the stack did not start"; }

sql() { compose exec -T postgres psql -U koonj -d koonj -Atc "$1"; }
remote="FROM pg_stat_activity a JOIN pg_stat_ssl s USING (pid) WHERE a.client_addr IS NOT NULL"
# The server, transfer worker and notification worker share a database user, so count client addresses.
all_database_clients() { [ "$(sql "SELECT count(DISTINCT client_addr) $remote" | tr -d '\r')" -ge 4 ]; }
eventually "expected four PostgreSQL clients" all_database_clients
plain="$(sql "SELECT count(*) $remote AND NOT s.ssl" | tr -d '\r')"
[ "$plain" = 0 ] || die "$plain PostgreSQL connections are not encrypted"

connections() { compose exec -T rabbitmq su-exec rabbitmq rabbitmqctl -q --no-table-headers list_connections peer_host ssl | tr -d '\r'; }
all_broker_clients() { [ "$(connections | awk '$2=="true"{print $1}' | sort -u | grep -c .)" -ge 2 ]; }
# The two workers connect at startup. The API connects when it first dispatches a job.
eventually "expected two RabbitMQ clients over TLS" all_broker_clients
if connections | grep -w false; then die "a RabbitMQ connection is not encrypted"; fi

echo "Untrusted certificate"
# Replace the CA that the clients trust. PostgreSQL and RabbitMQ keep their certificates.
cp -R "$work/certs" "$work/untrusted"
"$docker_dir/generate-dev-certs.sh" -f -d "$work/untrusted" >/dev/null
sed -i.bak "s#^KOONJ_INTERNAL_TLS_DIR=.*#KOONJ_INTERNAL_TLS_DIR=$work/untrusted#" "$work/env"
rejected() { # name, docker compose run arguments...
  local name="koonj-internal-tls-test-$$-$1"; shift
  compose run -d --no-deps --name "$name" "$@" >/dev/null
  for _ in $(seq 90); do
    if docker logs "$name" 2>&1 | grep -E 'PKIX path|valid certification path' >/dev/null; then docker rm -f "$name" >/dev/null; return; fi
    sleep 1
  done
  docker logs --tail 40 "$name" >&2
  docker rm -f "$name" >/dev/null
  die "$name did not reject the certificate"
}
rejected database koonj-server
# Trust the database again by not checking it, so the worker reaches the broker.
rejected broker -e KOONJ_DB_URL='jdbc:postgresql://postgres:5432/koonj?sslmode=require' koonj-notification-worker
echo "All internal TLS checks passed"
