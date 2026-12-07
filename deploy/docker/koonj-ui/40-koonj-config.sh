#!/bin/sh
# =============================================================================
# Koonj UI — runtime config.js
# =============================================================================
# Run by the Nginx image's entrypoint (/docker-entrypoint.d) before Nginx
# starts. Writes browser-facing settings into config.js so published images
# work without rebuilding or editing files inside the container.
#
# Environment variables used:
#   KOONJ_KEYCLOAK_URL        — public Keycloak URL without the realm path,
#                               e.g. https://auth.example.com.
#   KOONJ_IDENTITY_PROVIDERS  — comma-separated Keycloak identity provider
#                               aliases enabled for social sign-in (google,
#                               github). Empty hides the sign-in shortcuts.
# When both are empty, the config.js shipped in the image is left unchanged.
# =============================================================================
set -eu

CONFIG=/usr/share/nginx/html/config.js
url="${KOONJ_KEYCLOAK_URL:-}"
providers="${KOONJ_IDENTITY_PROVIDERS:-}"

if [ -z "$url" ] && [ -z "$providers" ]; then
    echo "$0: KOONJ_KEYCLOAK_URL and KOONJ_IDENTITY_PROVIDERS are not set; keeping the existing config.js"
    exit 0
fi

while [ "${url%/}" != "$url" ]; do url="${url%/}"; done

# Only URL characters are allowed, so the value cannot break out of the JS string.
if [ -n "$url" ] && ! printf '%s' "$url" | grep -Eq '^https?://[A-Za-z0-9._~:/?#@!$&()*+,;=%-]+$'; then
    echo "$0: KOONJ_KEYCLOAK_URL must be an http(s) URL without quotes or spaces" >&2
    exit 1
fi

# Build a JSON array from the supported aliases only.
list=""
for alias in $(printf '%s' "$providers" | tr ',' ' ' | tr '[:upper:]' '[:lower:]'); do
    case "$alias" in
        google|github) list="${list:+$list, }\"$alias\"" ;;
        *) echo "$0: ignoring unsupported identity provider '$alias' (use google or github)" >&2 ;;
    esac
done

cat > "$CONFIG" <<CONFIG_EOF
// Generated at container start from KOONJ_KEYCLOAK_URL and KOONJ_IDENTITY_PROVIDERS.
window.KOONJ_CONFIG = { keycloakUrl: "$url", identityProviders: [$list] }
CONFIG_EOF
echo "$0: config.js uses Keycloak at ${url:-the build default} with identity providers [${list}]"
