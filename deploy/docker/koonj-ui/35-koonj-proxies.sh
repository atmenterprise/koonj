#!/bin/sh
# =============================================================================
# Koonj UI — trusted reverse proxies
# =============================================================================
# Run by the Nginx image's entrypoint (/docker-entrypoint.d) before Nginx
# starts. Writes the list of proxies whose X-Forwarded-* headers are accepted.
#
# Environment variables used:
#   KOONJ_TRUSTED_PROXIES  — comma-separated IP addresses or CIDR ranges of the
#                            load balancers or TLS proxies in front of koonj-ui,
#                            e.g. 10.0.0.5,192.168.10.0/24. Empty trusts none.
# =============================================================================
set -eu

CONFIG="${KOONJ_PROXIES_CONFIG:-/etc/nginx/conf.d/koonj-trusted-proxies.conf}"

entries=""
for proxy in $(printf '%s' "${KOONJ_TRUSTED_PROXIES:-}" | tr ',' ' '); do
    # Only address characters are allowed, so a value cannot add Nginx directives.
    # Nginx validates the address itself when it starts.
    if ! printf '%s' "$proxy" | grep -Eq '^([0-9]{1,3}(\.[0-9]{1,3}){3}|[0-9A-Fa-f.]*:[0-9A-Fa-f:.]+)(/[0-9]{1,3})?$'; then
        echo "$0: KOONJ_TRUSTED_PROXIES must list IP addresses or CIDR ranges separated by commas; got '$proxy'" >&2
        exit 1
    fi
    entries="${entries}    ${proxy} 1;
"
done

cat > "$CONFIG" <<CONFIG_EOF
# Generated at container start from KOONJ_TRUSTED_PROXIES.
geo \$koonj_trusted_proxy {
    default 0;
${entries}}
CONFIG_EOF
echo "$0: trusted proxies: ${KOONJ_TRUSTED_PROXIES:-none}"
