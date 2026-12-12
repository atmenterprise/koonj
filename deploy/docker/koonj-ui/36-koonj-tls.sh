#!/bin/sh
# =============================================================================
# Koonj UI — HTTP and HTTPS listeners
# =============================================================================
# Run by the Nginx image's entrypoint (/docker-entrypoint.d) before Nginx
# starts. Writes the server blocks for the selected mode. Every listener that
# serves Koonj includes the same locations (koonj-locations.inc).
#
# Environment variables used:
#   KOONJ_TLS_MODE          — http (default): HTTP only
#                             both: HTTP and HTTPS
#                             redirect: HTTPS, with HTTP redirected to it
#   KOONJ_TLS_CERT_FILE     — PEM certificate with intermediates, relative to
#                             /etc/koonj/tls (default: tls.crt)
#   KOONJ_TLS_KEY_FILE      — unencrypted PEM private key, relative to
#                             /etc/koonj/tls (default: tls.key)
#   KOONJ_UI_HTTPS_PORT     — public HTTPS port used in redirects (default: 443)
#   KOONJ_KEYCLOAK_URL      — checked so an HTTP URL that browsers block is logged
#   KOONJ_TLS_HSTS_MAX_AGE  — HSTS lifetime in seconds, redirect mode only
#                             (default: 0, which sends no header)
# =============================================================================
set -eu

CONFIG=/etc/nginx/conf.d/koonj-listeners.conf
LOCATIONS=/etc/nginx/conf.d/koonj-locations.inc
TLS_DIR=/etc/koonj/tls

mode="${KOONJ_TLS_MODE:-http}"
port="${KOONJ_UI_HTTPS_PORT:-443}"
hsts="${KOONJ_TLS_HSTS_MAX_AGE:-0}"

fail() { echo "$0: $1" >&2; exit 1; }

case "$mode" in
    http|both|redirect) ;;
    *) fail "KOONJ_TLS_MODE must be http, both or redirect; got '$mode'" ;;
esac
case "$hsts" in
    *[!0-9]*) fail "KOONJ_TLS_HSTS_MAX_AGE must be a number of seconds; got '$hsts'" ;;
esac
# HSTS makes browsers refuse HTTP for this host, so it cannot be combined with an HTTP listener.
if [ "$mode" != redirect ] && [ "$hsts" -gt 0 ]; then
    fail "KOONJ_TLS_HSTS_MAX_AGE requires KOONJ_TLS_MODE=redirect"
fi

# Prints the full path of a file under TLS_DIR.
tls_file() {
    case "$2" in
        /*|*..*|*[!A-Za-z0-9._/-]*) fail "$1 must be a file name or path inside the certificate directory; got '$2'" ;;
    esac
    [ -r "$TLS_DIR/$2" ] || fail "cannot read $1 at $TLS_DIR/$2. KOONJ_TLS_MODE=$mode needs a certificate and key; with Docker Compose, add docker-compose.tls.yml and set KOONJ_TLS_CERT_DIR"
    printf '%s' "$TLS_DIR/$2"
}

if [ "$mode" != http ]; then
    case "$port" in
        ''|*[!0-9]*) fail "KOONJ_UI_HTTPS_PORT must be a port number; got '$port'" ;;
    esac
    { [ "$port" -ge 1 ] && [ "$port" -le 65535 ]; } || fail "KOONJ_UI_HTTPS_PORT must be between 1 and 65535; got '$port'"

    cert="$(tls_file KOONJ_TLS_CERT_FILE "${KOONJ_TLS_CERT_FILE:-tls.crt}")"
    key="$(tls_file KOONJ_TLS_KEY_FILE "${KOONJ_TLS_KEY_FILE:-tls.key}")"
    cert_public="$(openssl x509 -in "$cert" -noout -pubkey 2>/dev/null)" || fail "$cert is not a PEM certificate"
    key_public="$(openssl pkey -in "$key" -passin pass: -pubout 2>/dev/null)" || fail "$key is not an unencrypted PEM private key"
    [ "$cert_public" = "$key_public" ] || fail "$key does not belong to the first certificate in $cert"
    case "${KOONJ_KEYCLOAK_URL:-}" in
        http://localhost|http://localhost[:/]*|http://127.0.0.1|http://127.0.0.1[:/]*) ;;
        http://*) echo "$0: WARNING: browsers block an HTTPS console from using the HTTP Keycloak URL $KOONJ_KEYCLOAK_URL" >&2 ;;
    esac
    openssl x509 -in "$cert" -noout -checkend 0 >/dev/null || echo "$0: WARNING: $cert has expired" >&2
fi

http_server() {
    cat <<CONFIG_EOF
server {
    listen 80;
    server_name _;
    include $LOCATIONS;
}
CONFIG_EOF
}

redirect_server() {
    suffix=""
    [ "$port" -eq 443 ] || suffix=":$port"
    cat <<CONFIG_EOF
server {
    listen 80;
    server_name _;
    location = /healthz {
        access_log off;
        default_type text/plain;
        return 200 "ok\n";
    }
    # 308 keeps the request method and body.
    location / {
        return 308 https://\$host$suffix\$request_uri;
    }
}
CONFIG_EOF
}

https_server() {
    cat <<CONFIG_EOF
server {
    listen 443 ssl;
    http2 on;
    server_name _;
    ssl_certificate     $cert;
    ssl_certificate_key $key;
    ssl_protocols       TLSv1.2 TLSv1.3;
    ssl_session_cache   shared:koonj_tls:10m;
    ssl_session_timeout 1d;
    ssl_session_tickets off;
    include $LOCATIONS;
}
CONFIG_EOF
}

{
    echo "# Generated at container start from KOONJ_TLS_MODE=$mode."
    # Nginx omits a header whose value is empty.
    echo 'map $scheme $koonj_hsts {'
    [ "$hsts" -eq 0 ] || echo "    https \"max-age=$hsts\";"
    echo '    default "";'
    echo '}'
    case "$mode" in
        http)     http_server ;;
        both)     http_server; https_server ;;
        redirect) redirect_server; https_server ;;
    esac
} > "$CONFIG"
echo "$0: KOONJ_TLS_MODE=$mode"
