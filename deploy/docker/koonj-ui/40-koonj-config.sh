#!/bin/sh
# =============================================================================
# Koonj UI — runtime config.js
# =============================================================================
# Run by the Nginx image's entrypoint (/docker-entrypoint.d) before Nginx
# starts. Writes the browser-facing Keycloak URL into config.js so published
# images work without rebuilding or editing files inside the container.
#
# Environment variables used:
#   KOONJ_KEYCLOAK_URL  — public Keycloak URL without the realm path,
#                         e.g. https://auth.example.com. When empty, the
#                         config.js shipped in the image is left unchanged.
# =============================================================================
set -eu

CONFIG=/usr/share/nginx/html/config.js
url="${KOONJ_KEYCLOAK_URL:-}"

if [ -z "$url" ]; then
    echo "$0: KOONJ_KEYCLOAK_URL is not set; keeping the existing config.js"
    exit 0
fi

while [ "${url%/}" != "$url" ]; do url="${url%/}"; done

# Only URL characters are allowed, so the value cannot break out of the JS string.
if ! printf '%s' "$url" | grep -Eq '^https?://[A-Za-z0-9._~:/?#@!$&()*+,;=%-]+$'; then
    echo "$0: KOONJ_KEYCLOAK_URL must be an http(s) URL without quotes or spaces" >&2
    exit 1
fi

cat > "$CONFIG" <<EOF
// Generated at container start from KOONJ_KEYCLOAK_URL.
window.KOONJ_CONFIG = { keycloakUrl: "$url" }
EOF
echo "$0: config.js uses Keycloak at $url"
