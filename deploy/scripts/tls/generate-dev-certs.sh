#!/bin/sh
# =============================================================================
# Koonj — development certificates
# =============================================================================
# Creates a throwaway CA and a certificate signed by it, for local testing only.
#
#   ./generate-dev-certs.sh [-f] [-d directory] [hostname-or-IPv4 ...]
#
# Writes tls.crt, tls.key and ca.crt to ./certs, or to the directory given with
# -d. Trust ca.crt in your browser or HTTP client. The CA key is discarded, so
# running the script again (-f replaces existing files) creates a new CA.
# =============================================================================
set -eu

dir=certs
force=false
while getopts d:f option; do
    case "$option" in
        d) dir="$OPTARG" ;;
        f) force=true ;;
        *) echo "Usage: $0 [-f] [-d directory] [hostname-or-IPv4 ...]" >&2; exit 2 ;;
    esac
done
shift $((OPTIND - 1))

names="DNS:localhost,IP:127.0.0.1,IP:::1,DNS:koonj-ui,DNS:koonj-server,DNS:keycloak,DNS:postgres,DNS:rabbitmq"
for name in "$@"; do
    case "$name" in
        ''|*[!A-Za-z0-9.*-]*) echo "$0: invalid hostname '$name'" >&2; exit 2 ;;
        *[!0-9.]*) names="$names,DNS:$name" ;;
        *) names="$names,IP:$name" ;;
    esac
done

if [ "$force" = false ]; then
    for file in tls.crt tls.key ca.crt; do
        if [ -e "$dir/$file" ]; then
            echo "$0: $dir/$file already exists; use -f to replace it" >&2
            exit 1
        fi
    done
fi

umask 077
work="$(mktemp -d)"
trap 'rm -rf "$work"' EXIT
trap 'exit 1' HUP INT TERM

cat > "$work/openssl.cnf" <<CONFIG_EOF
[req]
distinguished_name = name
prompt = no
[name]
CN = Koonj development
[ca]
basicConstraints = critical,CA:TRUE
keyUsage = critical,keyCertSign,cRLSign
subjectKeyIdentifier = hash
[server]
basicConstraints = critical,CA:FALSE
keyUsage = critical,digitalSignature,keyEncipherment
extendedKeyUsage = serverAuth
subjectKeyIdentifier = hash
authorityKeyIdentifier = keyid
subjectAltName = $names
CONFIG_EOF

openssl req -x509 -newkey rsa:2048 -nodes -sha256 -days 397 -config "$work/openssl.cnf" -extensions ca \
    -subj "/CN=Koonj development CA" -keyout "$work/ca.key" -out "$work/ca.crt" 2>/dev/null
openssl req -new -newkey rsa:2048 -nodes -sha256 -config "$work/openssl.cnf" \
    -subj "/CN=localhost" -keyout "$work/tls.key" -out "$work/tls.csr" 2>/dev/null
openssl x509 -req -in "$work/tls.csr" -CA "$work/ca.crt" -CAkey "$work/ca.key" -set_serial "0x$(openssl rand -hex 8)" \
    -sha256 -days 397 -extfile "$work/openssl.cnf" -extensions server -out "$work/tls.crt" 2>/dev/null

mkdir -p "$dir"
chmod 755 "$dir"
cp "$work/tls.crt" "$work/tls.key" "$work/ca.crt" "$dir/"
# Keycloak runs as another user and must read the key. Do not do this with a real key.
chmod 644 "$dir/tls.key" "$dir/tls.crt" "$dir/ca.crt"
echo "Wrote tls.crt, tls.key and ca.crt to $dir for $names"
echo "These are for development only. Trust $dir/ca.crt to avoid browser warnings."
