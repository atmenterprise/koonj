#!/usr/bin/env bash
# Checks the HTTP and HTTPS behavior of a built koonj-ui image against a stub API.
# Usage: .github/scripts/test-koonj-ui.sh [image]
set -euo pipefail

image="${1:-koonj-ui:test}"
repo="$(cd "$(dirname "$0")/../.." && pwd)"
work="$(mktemp -d)"
run="koonj-ui-test-$$"

cleanup() {
  docker ps -aq --filter "label=$run" | xargs docker rm -f >/dev/null 2>&1 || true
  docker network rm "$run" >/dev/null 2>&1 || true
  rm -rf "$work"
}
trap cleanup EXIT

die() { echo "FAIL: $*" >&2; exit 1; }
check() { [ "$2" = "$3" ] || die "$1: expected '$3', got '$2'"; }

start() { # name, docker arguments...
  local name="$1"; shift
  docker run -d --name "$run-$name" --label "$run" --network "$run" -e KOONJ_API_UPSTREAM="$run-stub:8080" \
    -v "$work/certs:/etc/koonj/tls:ro" "$@" "$image" >/dev/null
  for _ in $(seq 30); do
    if docker exec "$run-$name" curl -sf -o /dev/null http://127.0.0.1/healthz 2>/dev/null; then return; fi
    sleep 0.5
  done
  docker logs "$run-$name" >&2
  die "$name did not start"
}
request() { # name, curl arguments...
  local name="$1"; shift
  docker exec "$run-$name" curl -s --cacert /etc/koonj/tls/ca.crt "$@"
}
status() { request "$@" -o /dev/null -w '%{http_code}' || true; }
header() { # header name, container name, curl arguments...
  local wanted="$1"; shift
  request "$@" -o /dev/null -D - | tr -d '\r' | sed -n "s/^$wanted: //Ip"
}
rejects() { # expected message, docker arguments...
  local message="$1" output; shift
  if output="$(docker run --rm --label "$run" -v "$work/certs:/etc/koonj/tls:ro" "$@" "$image" nginx -t 2>&1)"; then
    die "started despite: $message"
  fi
  grep -qF "$message" <<<"$output" || die "expected '$message' in: $output"
}

"$repo/deploy/scripts/tls/generate-dev-certs.sh" -d "$work/certs" koonj.test >/dev/null
"$repo/deploy/scripts/tls/generate-dev-certs.sh" -d "$work/other" >/dev/null
cp "$work/other/tls.key" "$work/certs/other.key"
openssl pkey -in "$work/certs/tls.key" -aes256 -passout pass:secret -out "$work/certs/encrypted.key"
chmod 755 "$work"
mkdir "$work/stub"
cat > "$work/stub/default.conf" <<'EOF'
server {
    listen 8080;
    default_type text/plain;
    client_max_body_size 0;
    location / { return 200 "$http_x_forwarded_proto|$http_host|$http_x_forwarded_port|$http_x_forwarded_for"; }
}
EOF
docker network create "$run" >/dev/null
docker run -d --name "$run-stub" --label "$run" --network "$run" -v "$work/stub:/etc/nginx/conf.d:ro" nginx:stable-alpine >/dev/null

echo "Forwarded headers"
start http
start proxied -e KOONJ_TRUSTED_PROXIES=127.0.0.1,10.0.0.0/8,fd00::/8
spoof=(-H 'X-Forwarded-Proto: https' -H 'X-Forwarded-For: 203.0.113.9')
paths=(/api/v1/x /api/v1/mcp/sse /api/v1/mcp/message /api/v1/admin/connectors /v3/api-docs /actuator/health)
for path in "${paths[@]}"; do
  url="http://127.0.0.1$path"
  check "untrusted $path" "$(request http -H 'Host: koonj.test:8081' "${spoof[@]}" "$url")" 'http|koonj.test:8081|8081|127.0.0.1'
  check "trusted $path" "$(request proxied -H 'Host: koonj.test' "${spoof[@]}" "$url")" 'https|koonj.test|443|203.0.113.9, 127.0.0.1'
  check "trusted port $path" "$(request proxied -H 'Host: koonj.test:8443' "${spoof[@]}" "$url")" 'https|koonj.test:8443|8443|203.0.113.9, 127.0.0.1'
  check "trusted http $path" "$(request proxied -H 'Host: koonj.test' "$url")" 'http|koonj.test|80|127.0.0.1'
done

echo "Modes"
start both -e KOONJ_TLS_MODE=both
start redirect -e KOONJ_TLS_MODE=redirect -e KOONJ_TLS_HSTS_MAX_AGE=300
start port -e KOONJ_TLS_MODE=redirect -e KOONJ_UI_HTTPS_PORT=8443 -e KOONJ_KEYCLOAK_URL=http://auth.test:8180
asset="$(docker exec "$run-http" sh -c 'cd /usr/share/nginx/html && ls assets/*.js | head -n 1')"
[ -n "$asset" ] || die "the image has no assets"

docker logs "$run-port" 2>&1 | grep -F "browsers block an HTTPS console" >/dev/null || die "no warning about an HTTP Keycloak URL"
check "http: HTTP" "$(status http http://localhost/)" 200
check "http: HTTPS is closed" "$(status http https://localhost/)" 000
check "both: HTTP" "$(status both http://localhost/)" 200
check "both: HTTPS" "$(status both https://localhost/)" 200
check "redirect: HTTP" "$(status redirect http://localhost/)" 308
check "redirect: HTTPS" "$(status redirect https://localhost/)" 200
check "redirect: health check" "$(status redirect http://localhost/healthz)" 200
check "redirect target" "$(header Location redirect 'http://localhost/catalog?q=a%20b')" 'https://localhost/catalog?q=a%20b'
check "redirect target with a port" "$(header Location port http://localhost/catalog)" 'https://localhost:8443/catalog'
check "HTTP/2" "$(request both -o /dev/null -w '%{http_version}' https://localhost/)" 2
for path in "${paths[@]}"; do
  check "both: HTTP $path" "$(request both "http://localhost$path")" 'http|localhost|80|127.0.0.1'
  check "both: HTTPS $path" "$(request both "https://localhost$path")" 'https|localhost|443|127.0.0.1'
done
check "HTTPS on another port" "$(request port -H 'Host: koonj.test:8443' https://localhost/api/v1/x)" 'https|koonj.test:8443|8443|127.0.0.1'

echo "Headers and protocols"
for path in / "/$asset" /api/v1/x; do
  check "both: no HSTS on $path" "$(header Strict-Transport-Security both "https://localhost$path")" ''
  check "redirect: HSTS on $path" "$(header Strict-Transport-Security redirect "https://localhost$path")" 'max-age=300'
  check "nosniff on $path" "$(header X-Content-Type-Options both "https://localhost$path")" nosniff
done
check "no HSTS over HTTP" "$(header Strict-Transport-Security redirect http://localhost/)" ''
check "TLS 1.2" "$(status both --tls-max 1.2 https://localhost/)" 200
check "TLS 1.1" "$(status both --tlsv1.0 --tls-max 1.1 --ciphers DEFAULT:@SECLEVEL=0 https://localhost/)" 000

echo "Large uploads"
docker exec "$run-both" sh -c 'head -c 268435456 /dev/zero > /tmp/bundle'
for scheme in http https; do
  check "256 MB upload over $scheme" "$(status both -H 'Expect:' -F file=@/tmp/bundle "$scheme://localhost/api/v1/admin/connectors")" 200
done

echo "Certificate renewal"
"$repo/deploy/scripts/tls/generate-dev-certs.sh" -f -d "$work/certs" koonj.test >/dev/null
check "old certificate until reload" "$(status both https://localhost/)" 000
docker exec "$run-both" nginx -s reload 2>/dev/null
for _ in $(seq 20); do [ "$(status both https://localhost/)" = 200 ] && break; sleep 0.5; done
check "new certificate after reload" "$(status both https://localhost/)" 200

echo "Invalid settings"
rejects "KOONJ_TLS_MODE must be" -e KOONJ_TLS_MODE=https
rejects "requires KOONJ_TLS_MODE=redirect" -e KOONJ_TLS_MODE=both -e KOONJ_TLS_HSTS_MAX_AGE=300
rejects "must be a number of seconds" -e KOONJ_TLS_MODE=redirect -e KOONJ_TLS_HSTS_MAX_AGE=1y
rejects "cannot read KOONJ_TLS_CERT_FILE" -e KOONJ_TLS_MODE=both -e KOONJ_TLS_CERT_FILE=missing.crt
rejects "inside the certificate directory" -e KOONJ_TLS_MODE=both -e KOONJ_TLS_KEY_FILE=../../passwd
rejects "is not a PEM certificate" -e KOONJ_TLS_MODE=both -e KOONJ_TLS_CERT_FILE=tls.key
rejects "is not an unencrypted PEM private key" -e KOONJ_TLS_MODE=both -e KOONJ_TLS_KEY_FILE=encrypted.key
rejects "does not belong to" -e KOONJ_TLS_MODE=both -e KOONJ_TLS_KEY_FILE=other.key
rejects "must be between 1 and 65535" -e KOONJ_TLS_MODE=both -e KOONJ_UI_HTTPS_PORT=70000
rejects "KOONJ_TRUSTED_PROXIES must list" -e KOONJ_TRUSTED_PROXIES='10.0.0.1;bad'

echo "All koonj-ui checks passed"
