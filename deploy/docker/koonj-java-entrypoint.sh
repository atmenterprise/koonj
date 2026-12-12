#!/bin/sh
# =============================================================================
# Koonj — trusted certificate authorities for the Java images
# =============================================================================
# Runs before the JVM in koonj-server, koonj-notification-worker and koonj-fuse,
# then replaces itself with the command it was given.
#
# Environment variables used:
#   KOONJ_CA_BUNDLE  — path to a PEM file of additional CAs to trust for outbound
#                      TLS, such as a private CA. The JVM's public CAs stay
#                      trusted. Empty leaves the JVM unchanged.
# =============================================================================
set -eu

fail() { echo "$0: $1" >&2; exit 1; }

if [ -n "${KOONJ_CA_BUNDLE:-}" ]; then
    { [ -f "$KOONJ_CA_BUNDLE" ] && [ -r "$KOONJ_CA_BUNDLE" ]; } || fail "cannot read KOONJ_CA_BUNDLE at $KOONJ_CA_BUNDLE"
    dir="$(mktemp -d)"
    store="${dir:?}/cacerts"
    cat "${JAVA_HOME:?}/lib/security/cacerts" > "$store"

    # keytool imports one certificate at a time.
    awk -v dir="${dir:?}" '
        /-----BEGIN CERTIFICATE-----/ { file = sprintf("%s/%04d.pem", dir, ++count) }
        file { print > file }
        /-----END CERTIFICATE-----/ { close(file); file = "" }
    ' "$KOONJ_CA_BUNDLE"
    count=0
    for certificate in "${dir:?}"/*.pem; do
        [ -e "$certificate" ] || fail "KOONJ_CA_BUNDLE at $KOONJ_CA_BUNDLE contains no PEM certificates"
        count=$((count + 1))
        output="$(keytool -importcert -noprompt -trustcacerts -alias "koonj-ca-$count" -file "$certificate" \
            -keystore "$store" -storepass changeit 2>&1)" || fail "certificate $count in KOONJ_CA_BUNDLE is not valid: $output"
    done
    export JDK_JAVA_OPTIONS="${JDK_JAVA_OPTIONS:+$JDK_JAVA_OPTIONS }-Djavax.net.ssl.trustStore=$store -Djavax.net.ssl.trustStorePassword=changeit"
    echo "$0: trusting $count additional certificate(s) from $KOONJ_CA_BUNDLE"
fi

exec "$@"
