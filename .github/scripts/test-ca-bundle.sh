#!/usr/bin/env bash
# Checks KOONJ_CA_BUNDLE in the built Java images with real HTTPS connections.
# Usage: .github/scripts/test-ca-bundle.sh <image>...
set -euo pipefail

repo="$(cd "$(dirname "$0")/../.." && pwd)"
work="$(mktemp -d)"
run="koonj-ca-test-$$"
trap 'docker rm -f "$run" >/dev/null 2>&1 || true; docker network rm "$run" >/dev/null 2>&1 || true; rm -rf "${work:?}"' EXIT
die() { echo "FAIL: $*" >&2; exit 1; }

certs="$repo/deploy/scripts/tls/generate-dev-certs.sh"
"$certs" -d "$work/certs" stub.test >/dev/null
"$certs" -d "$work/other" >/dev/null
cat "$work/other/ca.crt" "$work/certs/ca.crt" > "$work/both.crt"
echo "not a certificate" > "$work/empty.crt"
printf -- '-----BEGIN CERTIFICATE-----\nAAAA\n-----END CERTIFICATE-----\n' > "$work/broken.crt"
cat > "$work/Fetch.java" <<'EOF'
import java.net.URI;
import java.net.http.*;
import javax.net.ssl.*;
public class Fetch {
    public static void main(String[] args) throws Exception {
        var trust = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init((java.security.KeyStore) null);
        System.out.println("trusted=" + ((X509TrustManager) trust.getTrustManagers()[0]).getAcceptedIssuers().length);
        var response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create(args[0])).build(), HttpResponse.BodyHandlers.ofString());
        System.out.println("status=" + response.statusCode());
    }
}
EOF
javac --release 21 -d "$work" "$work/Fetch.java"
mkdir "$work/nginx"
cat > "$work/nginx/default.conf" <<'EOF'
server {
    listen 443 ssl;
    ssl_certificate /certs/tls.crt;
    ssl_certificate_key /certs/tls.key;
    location / { return 200 "ok"; }
}
EOF
chmod -R a+rX "$work"
docker network create "$run" >/dev/null
docker run -d --name "$run" --network "$run" --network-alias stub.test -v "$work/nginx:/etc/nginx/conf.d:ro" \
  -v "$work/certs:/certs:ro" nginx:stable-alpine >/dev/null

entrypoint=/usr/local/bin/koonj-java-entrypoint.sh
for image in "$@"; do
  fetch() { docker run --rm --network "$run" -v "$work:/test:ro" "$@" --entrypoint "$entrypoint" "$image" java -cp /test Fetch https://stub.test/ 2>&1; }
  grep -q "$entrypoint" <<<"$(docker image inspect -f '{{json .Config.Entrypoint}}' "$image")" || die "$image does not use $entrypoint"

  if output="$(fetch)"; then die "$image trusted a private CA without KOONJ_CA_BUNDLE"; fi
  grep -q 'PKIX path' <<<"$output" || die "$image failed for another reason: $output"
  public="$(sed -n 's/^trusted=//p' <<<"$output")"

  output="$(fetch -e KOONJ_CA_BUNDLE=/test/both.crt -e JDK_JAVA_OPTIONS=-Dkept=true)" || die "$image: $output"
  grep -q 'status=200' <<<"$output" || die "$image: $output"
  grep -q -- '-Dkept=true' <<<"$output" || die "$image dropped existing JDK_JAVA_OPTIONS"
  [ "$(sed -n 's/^trusted=//p' <<<"$output")" = $((public + 2)) ] || die "$image did not keep the $public public CAs: $output"

  for case in "missing.crt:cannot read KOONJ_CA_BUNDLE" "empty.crt:contains no PEM certificates" "broken.crt:is not valid"; do
    if output="$(fetch -e KOONJ_CA_BUNDLE="/test/${case%%:*}")"; then die "$image started with ${case%%:*}"; fi
    grep -q "${case#*:}" <<<"$output" || die "$image: expected '${case#*:}' in: $output"
  done
  echo "$image: OK"
done
echo "All CA bundle checks passed"
