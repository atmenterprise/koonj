#!/usr/bin/env bash
# Starts the packaged Keycloak with the HTTPS overlay and checks HTTP, HTTPS and the koonj-ui redirect URIs.
# Usage: .github/scripts/test-keycloak-tls.sh <docker directory of an extracted deployment ZIP>
set -euo pipefail

docker_dir="$(cd "$1" && pwd)"
work="$(mktemp -d)"
https_port=18543
http_port=18180
public="https://localhost:$https_port"

sed -E "s/^([A-Z_]+)=CHANGE_ME[^ ]*.*/\1=ci-config-only/" "$docker_dir/.env.example" > "$work/env"
cat >> "$work/env" <<EOF
KOONJ_PG_PORT=15432
KOONJ_TLS_CERT_DIR=$work/certs
KOONJ_KEYCLOAK_PORT=$http_port
KOONJ_KEYCLOAK_HTTPS_PORT=$https_port
KOONJ_KEYCLOAK_EXTERNAL_URL=$public
KOONJ_PUBLIC_UI_URL=https://koonj.test:8443
KOONJ_PUBLIC_UI_HTTP_URL=http://localhost:8080
EOF
compose() {
  docker compose -p "koonj-keycloak-test-$$" --env-file "$work/env" \
    -f "$docker_dir/docker-compose.yml" -f "$docker_dir/docker-compose.tls.yml" "$@"
}
trap 'compose down -v >/dev/null 2>&1 || true; rm -rf "$work"' EXIT

die() { echo "FAIL: $*" >&2; exit 1; }
check() { [ "$2" = "$3" ] || die "$1: expected '$3', got '$2'"; }

"$docker_dir/generate-dev-certs.sh" -d "$work/certs" >/dev/null
# --wait also proves that the HTTP health check works with a certificate configured.
compose up -d --wait postgres keycloak || { compose logs keycloak >&2; die "Keycloak did not become healthy"; }

request() { curl -s --cacert "$work/certs/ca.crt" "$@"; }
issuer() { request "$1/realms/koonj/.well-known/openid-configuration" | sed -E 's/.*"issuer":"([^"]+)".*/\1/'; }
sign_in() { # redirect URI
  request -o /dev/null -w '%{http_code}' -G "$public/realms/koonj/protocol/openid-connect/auth" \
    -d client_id=koonj-ui -d response_type=code -d scope=openid -d code_challenge_method=S256 \
    -d code_challenge=E9Melhoa2OwvFrEMTJguCHaoeK1t8URWbuGJSstw-cM --data-urlencode "redirect_uri=$1"
}

check "issuer over HTTPS" "$(issuer "$public")" "$public/realms/koonj"
check "issuer over internal HTTP" "$(issuer "http://localhost:$http_port")" "$public/realms/koonj"
check "signing keys over internal HTTP" \
  "$(request -o /dev/null -w '%{http_code}' "http://localhost:$http_port/realms/koonj/protocol/openid-connect/certs")" 200
check "HTTPS console sign-in" "$(sign_in https://koonj.test:8443/)" 200
check "HTTP localhost console sign-in" "$(sign_in http://localhost:8080/)" 200
check "unlisted redirect URI" "$(sign_in http://koonj.test/)" 400
echo "All Keycloak HTTPS checks passed"
