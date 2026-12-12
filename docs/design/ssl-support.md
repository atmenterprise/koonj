# Plan: SSL/TLS support (HTTP and HTTPS)

Status: Implemented (all phases)
Related branch: `54-enable-ssl-support`

## Goals

1. **Both protocols are supported.** Koonj runs over HTTP only, over HTTP and HTTPS at the same time, or over HTTPS with HTTP redirected. The operator chooses.
2. **Nothing changes by default.** An existing HTTP deployment upgrades without certificates or new settings.
3. **Operators bring their own certificates.** PEM files from a public CA, a private CA or a self-signed CA all work, and can be renewed without rebuilding images.
4. **Outbound connections can trust a private CA**, without turning off certificate checks.

### Non-goals

- Issuing or renewing certificates (ACME/Let's Encrypt). Koonj reads files that another tool maintains.
- Mutual TLS, or client certificate sign-in.
- TLS for the optional OpenObserve overlay. An external HTTPS OpenObserve already works by URL.
- SMB encryption for the Samba gateway, which is not TLS.

## Protocol modes

A new setting, `KOONJ_TLS_MODE`, controls the console and the API behind it:

| Mode | Port 80 | Port 443 | Use it for |
|---|---|---|---|
| `http` (default) | Serves Koonj | Closed | Local use, API clients on trusted networks, or TLS ending at an external load balancer |
| `both` | Serves Koonj | Serves Koonj | Supporting HTTP and HTTPS clients together, or migrating gradually |
| `redirect` | Redirects to HTTPS (308) | Serves Koonj | Production |

An invalid mode, or a missing or mismatched certificate and key, stops the container with a clear error. It must never fall back silently to HTTP.

### Limits of `both` mode

These come from browsers and OIDC, so the deployment guide must explain them:

1. **Keycloak has one public URL.** Tokens carry one issuer, and the server validates one issuer. In `both` mode that URL must be HTTPS, because browsers block an HTTPS page from calling an HTTP Keycloak. The HTTP console also signs in through the HTTPS Keycloak URL.
2. **Browser sign-in over plain HTTP is supported on `localhost` only.** The `koonj-ui` client requires PKCE with S256, which needs the Web Crypto API. Browsers only offer that API on HTTPS and `localhost`. People on other machines sign in over HTTPS. API clients, such as those using API keys, bearer tokens or Basic auth, can use HTTP from anywhere. We will not weaken PKCE to work around this.
3. **HSTS must stay off.** Once a browser receives an HSTS header, it refuses plain HTTP for that host.
4. **HTTP traffic is unencrypted.** Tokens, API keys and storage credentials sent over it can be read on the network.

## What the code does today

| Area | Current state |
|---|---|
| Console (Nginx) | Listens on port 80 only (`deploy/docker/nginx/default.conf.template`). |
| Forwarded protocol | Nginx sets `X-Forwarded-Proto $scheme`, replacing the `https` sent by an external proxy. `Host $host` also drops a non-default port. |
| Server | HTTP on 8080. No `server.ssl` or `server.forward-headers-strategy` setting. |
| CORS | `KOONJ_CORS_ALLOWED_ORIGINS` is an explicit list of origins, defaulting to `http://localhost` in Compose. |
| Keycloak | HTTP only in Compose. `KC_HOSTNAME` comes from `KOONJ_KEYCLOAK_EXTERNAL_URL`. The realm has `sslRequired: none` and a single redirect URI built from `KOONJ_PUBLIC_UI_URL`. |
| RabbitMQ clients | TLS can be turned on (`KOONJ_RABBITMQ_SSL`, `KOONJ_TRANSFER_RABBIT_SSL`). The bundled broker has no TLS listener. |
| PostgreSQL | JDBC URLs are hardcoded in Compose. The bundled database has no certificate. |
| SMTP | STARTTLS and implicit TLS work, with identity checks. |
| Storage endpoints | HTTPS is required unless `KOONJ_STORAGE_ALLOW_INSECURE_ENDPOINTS=true`. Compose hardcodes `true` and ignores the `false` in `.env.example`. |
| Private CAs | No setting. Compose hardcodes the server's `JAVA_OPTS`, and the images replace the Temurin entrypoint that can import certificates. |

## Target architecture

```
Browser / API / MCP client
   │  http :80   ─┐
   │  https :443 ─┴─► koonj-ui (Nginx) ──http──► koonj-server :8080
   │                                              (optional https :8443 for direct access)
   └─ https :8443 ──► Keycloak ◄──http :8080, key lookup── koonj-server

koonj-server / workers ──► PostgreSQL, RabbitMQ   plain by default, TLS optional
                       ──► S3, SMTP, webhooks     TLS, trusting public CAs + KOONJ_CA_BUNDLE
```

Public TLS ends at Nginx and Keycloak. Traffic inside the Compose network stays on HTTP unless the operator enables Phases 4 and 5.

HTTPS is added by a new overlay, so the base stack needs no certificate files and does not open port 443:

```bash
docker compose -f docker-compose.yml up -d                              # HTTP
docker compose -f docker-compose.yml -f docker-compose.tls.yml up -d    # HTTPS, with or without HTTP
```

## Settings

| Variable | Default | Purpose |
|---|---|---|
| `KOONJ_TLS_MODE` | `http`; the TLS overlay defaults to `redirect` | `http`, `both` or `redirect` |
| `KOONJ_TLS_CERT_DIR` | `./certs` | Host directory mounted read-only |
| `KOONJ_TLS_CERT_FILE` | `tls.crt` | Console certificate, including intermediates |
| `KOONJ_TLS_KEY_FILE` | `tls.key` | Unencrypted PEM private key |
| `KOONJ_UI_HTTPS_PORT` | `443` | Published HTTPS port, also used in redirects |
| `KOONJ_TLS_HSTS_MAX_AGE` | `0` (off) | HSTS lifetime in seconds. Only allowed in `redirect` mode |
| `KOONJ_TRUSTED_PROXIES` | empty | CIDRs whose `X-Forwarded-*` headers Nginx accepts |
| `KOONJ_FORWARD_HEADERS_STRATEGY` | `native` | How the server reads forwarded headers |
| `KOONJ_PUBLIC_UI_HTTP_URL` | empty | Additional HTTP console URL for Keycloak redirects in `both` mode |
| `KOONJ_KEYCLOAK_HTTPS_PORT` | `8543` | Published Keycloak HTTPS port |
| `KOONJ_KEYCLOAK_HTTPS_BIND` | `127.0.0.1` | Host address for the Keycloak HTTPS port |
| `KOONJ_KEYCLOAK_TLS_CERT_FILE`, `_KEY_FILE` | console certificate and key | For a separate Keycloak hostname |
| `KOONJ_CA_BUNDLE_FILE` | `./ca-bundle.crt` | Host path of the bundle, used by `docker-compose.ca.yml` |
| `KOONJ_CA_BUNDLE` | empty | Container path to a PEM file of additional trusted CAs |
| `KOONJ_SERVER_TLS_ENABLED` | `false` | Adds an HTTPS connector to the server |
| `KOONJ_SERVER_TLS_PORT` | `8443` | Port for that connector |
| `KOONJ_SERVER_TLS_CERT`, `KOONJ_SERVER_TLS_KEY` | empty | Paths to the server's PEM files |
| `KOONJ_SERVER_ADDRESS` | all interfaces | Bind address for HTTP 8080. Use `127.0.0.1` to make direct access HTTPS only |
| `KOONJ_RABBITMQ_CA_FILE`, `KOONJ_TRANSFER_RABBIT_CA_FILE` | empty | PEM file of CAs to trust for RabbitMQ |
| `KOONJ_INTERNAL_TLS_DIR` | `./certs-internal` | Certificate files for the bundled PostgreSQL and RabbitMQ |
| `KOONJ_DB_URL`, `KEYCLOAK_DB_URL` | current URLs | Now overridable in Compose, so TLS options can be added |

Existing settings that change:

- `KOONJ_PUBLIC_UI_URL` is the main URL used in invitations. Use the HTTPS URL in `both` and `redirect` modes.
- `KOONJ_CORS_ALLOWED_ORIGINS` must list both origins in `both` mode.
- `KOONJ_KEYCLOAK_EXTERNAL_URL` must be HTTPS in `both` and `redirect` modes.
- `KOONJ_STORAGE_ALLOW_INSECURE_ENDPOINTS` takes effect in Compose (see Phase 3).

Example for `both` mode:

```dotenv
KOONJ_TLS_MODE=both
KOONJ_PUBLIC_UI_URL=https://koonj.example.com
KOONJ_PUBLIC_UI_HTTP_URL=http://localhost
KOONJ_CORS_ALLOWED_ORIGINS=https://koonj.example.com,http://koonj.example.com,http://localhost
KOONJ_KEYCLOAK_EXTERNAL_URL=https://auth.example.com:8543
KOONJ_KEYCLOAK_HTTPS_BIND=0.0.0.0
```

## Phases

| Phase | Outcome | Depends on |
|---|---|---|
| 0. Protocol awareness | Koonj behaves correctly behind any TLS proxy | None |
| 1. Console and API | HTTP, both, or redirect at Nginx | 0 |
| 2. Keycloak sign-in | Sign-in works in every mode | 1 |
| 3. Outbound trust | Private CAs work and the storage HTTP setting takes effect | None |
| 4. Direct server HTTPS | HTTPS without Nginx, alongside HTTP | 0 |
| 5. Internal services | Optional TLS for PostgreSQL and RabbitMQ | None |

**Phases 0 to 2 are the minimum release.** Release Phases 1 and 2 together: an HTTPS console can't sign in through an HTTP Keycloak, except where browsers exempt `localhost`.

### Phase 0: Protocol awareness

**Nginx** (`default.conf.template` and `koonj-ui/nginx.conf`)

- Pass on the incoming `X-Forwarded-Proto` only when the client address is in `KOONJ_TRUSTED_PROXIES`. Otherwise use `$scheme`, so clients cannot fake it.
- Use `$http_host` instead of `$host`, and send `X-Forwarded-Port`, to keep non-default ports. Without the port header, Tomcat resets the port to 80 or 443.
- Add `35-koonj-proxies.sh`, run at container start, to turn `KOONJ_TRUSTED_PROXIES` into Nginx configuration.
- Send the same forwarded headers from every proxied location. `/api/` in `koonj-ui/nginx.conf` currently sends none.

**Server**

- Set `server.forward-headers-strategy: ${KOONJ_FORWARD_HEADERS_STRATEGY:native}` in `application.yml`. Tomcat's native handling only trusts proxies on private addresses by default.
- **Disable Spring Security's HSTS header** in `SecurityConfiguration`. Spring sends it on requests it sees as secure, so fixing the forwarded protocol would otherwise turn on HSTS for API responses and break `both` mode. Nginx becomes the only place that sets HSTS.

**Tests:** HTTP and forwarded-HTTPS requests report the right scheme; neither returns HSTS; CORS accepts both listed origins and rejects others.

**Done when** a deployment behind an external TLS proxy sees `https`, and plain HTTP works as before.

### Phase 1: HTTPS for the console and API

**Nginx**

- Move the shared `location` blocks into `koonj-locations.inc.template`, so HTTP and HTTPS cannot drift apart. API, MCP streaming and connector uploads behave the same on both.
- Add `36-koonj-tls.sh`, run at container start. It validates the mode, files and HSTS setting, then writes the server blocks for that mode. Plain `envsubst` cannot express optional blocks.
- Allow TLS 1.2 and 1.3 only, and enable HTTP/2 on the HTTPS listener.
- Redirect with 308 so request methods and bodies are kept, and include `KOONJ_UI_HTTPS_PORT` when it isn't 443.
- Add `/healthz`, which is never redirected, and use it in both the Dockerfile and Compose health checks.
- Repeat the security headers and HSTS in `/assets/`. Nginx drops inherited `add_header` values when a location sets its own, as `/assets/` does now.

**Image and Compose**

- In `koonj-ui/Dockerfile`, copy the new files, expose 443, default `KOONJ_TLS_MODE` to `http`, and add the new files to the cleanup step. That step stops them being served as web content.
- Add `docker-compose.tls.yml` with the port, certificate mount and settings.

**Development certificates:** add `deploy/scripts/tls/generate-dev-certs.sh`, which creates a local CA and certificates for `localhost` and the service names. Add `certs/`, `*.key` and `*.pem` to `.gitignore`, after checking no tracked files match.

**Renewal:** replace the files, then run `docker compose exec koonj-ui nginx -s reload`. Mounting a directory instead of single files lets the container see replaced files.

**Done when** all three modes pass the smoke test described under Testing.

### Phase 2: Keycloak and sign-in

**Keycloak, in the TLS overlay**

- Set `KC_HTTPS_CERTIFICATE_FILE` and `KC_HTTPS_CERTIFICATE_KEY_FILE`, and publish container port 8443. The key must be readable by Keycloak's non-root user.
- Keep internal HTTP on 8080, so `KOONJ_AUTH_JWK_SET_URI` and the FUSE token URL need no change. The base file publishes this port on `127.0.0.1` only.
- **Keep the health check working.** Keycloak's management port (9000) can switch to HTTPS when a certificate is configured, and the current check sends plain HTTP. Set `KC_HTTP_MANAGEMENT_SCHEME=http`, which the pinned version (26.8.2) supports.
- Accept forwarded headers only from `KOONJ_TRUSTED_PROXIES`, because browsers can now connect to Keycloak directly.

**Realm**

- Add `KOONJ_PUBLIC_UI_HTTP_URL` to the `koonj-ui` client's redirect and post-logout URIs, and pass it to Keycloak in Compose. `webOrigins: "+"` follows the redirect URIs.
- Keep `sslRequired: none` as shipped, because HTTP remains supported. Recommend `external` in the guide for `redirect` deployments.
- **Existing installs need a manual step.** The realm file is only imported on first start. Document the Admin Console and `kcadm.sh` steps to add the redirect URIs. Social sign-in callback URLs at Google and GitHub also need updating.

**Issuer change:** moving Keycloak to HTTPS changes the token issuer. Users sign in again, and other clients must fetch new tokens from the new URL.

**UI:** no new screens. Check that all API calls use relative URLs. When the console is opened over plain HTTP on a host other than `localhost`, show a clear message that browser sign-in needs HTTPS instead of a failed sign-in. Detect this with `window.isSecureContext`, and add a UI test for it.

**Done when** sign-in, token refresh and sign-out work over HTTPS from any machine and over HTTP on `localhost`; a remote HTTP browser sees the message; and API clients can call the API over HTTP from another machine in `http` and `both` modes.

### Phase 3: Outbound trust

- A shared startup script, `koonj-java-entrypoint.sh`, is the entrypoint of the server, notification worker and FUSE images. The transfer worker uses the server image. If `KOONJ_CA_BUNDLE` is set, the script copies the JVM's default truststore to a temporary file, imports every certificate in the bundle and points the JVM at the copy. Public CAs stay trusted, and it works as a non-root user.
- The container stops if the bundle is unreadable, contains no certificates or contains an invalid one.
- `tini`, signal handling, existing `JDK_JAVA_OPTIONS` and JVM memory options are kept.
- `docker-compose.ca.yml` mounts the bundle into the Java services and Keycloak (`KC_TRUSTSTORE_PATHS`).
- **Storage connectors:** the S3 connector's Netty client uses the JVM's trusted CAs, which was tested. Connectors with a native or custom TLS client would need a change in the `storage-connectors` repository.
- `mcp-bridge.mjs` runs on the user's machine, so the guide documents `NODE_EXTRA_CA_CERTS`.
- Compose now passes `KOONJ_STORAGE_ALLOW_INSECURE_ENDPOINTS` from `.env` instead of always using `true`. It falls back to `true` when unset. New installs get `false` from `.env.example`, and HTTP storage stays available by choice.

> **Upgrade note:** most existing `.env` files contain `false`, copied from the example and ignored until now. The setting is checked when a connection is created or edited, so existing HTTP connections keep working. Set it to `true` to add or edit one.

There is no "trust all certificates" option.

**Done when** connections that use a private CA succeed with the bundle and fail without it.

### Phase 4: Direct HTTPS on the server

This is for installs that run the JAR without Nginx.

- Keep the existing HTTP connector on 8080 and add a second Tomcat connector for HTTPS, in a new `ServerTlsConfiguration`. Spring Boot's `server.ssl` is not enough because it converts the only connector to HTTPS.
- Load PEM files, allow TLS 1.2 and 1.3, and refuse to start if the files are invalid.
- Check the files every minute and apply renewed certificates without a restart. Keep the current certificate if the new files are invalid.
- Map `server.address` to `KOONJ_SERVER_ADDRESS`. Health checks and Nginx keep using 8080.

**Tests:** both connectors serve the same request; with TLS disabled only HTTP listens; invalid files stop startup; authentication and permissions are identical on both.

### Phase 5: PostgreSQL and RabbitMQ

This does not need Phase 3. The PostgreSQL driver (`sslrootcert`) and Spring's RabbitMQ client can each be given a CA file directly.

**External services** need configuration only:

- PostgreSQL: set `KOONJ_DB_URL` and `KEYCLOAK_DB_URL` with `sslmode=verify-full`.
- RabbitMQ: set `KOONJ_RABBITMQ_SSL=true`, port 5671 and, for a private CA, `KOONJ_RABBITMQ_CA_FILE`. `KOONJ_TRANSFER_RABBIT_CA_FILE` overrides it for transfers. The certificate and hostname are checked.

**Bundled services** get a second overlay, `docker-compose.tls-internal.yml`:

- PostgreSQL: `ssl=on`. It accepts plain and TLS connections on the same port.
- RabbitMQ: `30-koonj-tls.conf` adds a TLS listener on 5671, keeping 5672.
- The certificate must include the names `postgres` and `rabbitmq`, so it has its own directory, `KOONJ_INTERNAL_TLS_DIR`. Only the two services see the key. Clients mount `ca.crt` alone.
- Each service copies the key at startup so that only its own user can read it, as PostgreSQL requires.

**Pitfall:** naming an SSL bundle in `spring.rabbitmq.ssl.bundle` turns TLS on even when `ssl.enabled` is `false`. `application.yml` leaves the name empty unless TLS is on.

**Done when** the stack runs an archive and recall job with TLS on both services, and again without it.

## File changes

| File | Phase | Change |
|---|---|---|
| `deploy/docker/nginx/default.conf.template` | 0, 1 | Forwarded headers; shared settings only |
| `deploy/docker/nginx/koonj-locations.inc.template` | 1 | **New.** Shared locations |
| `deploy/docker/koonj-ui/35-koonj-proxies.sh` | 0 | **New.** Trusted proxy list |
| `deploy/docker/koonj-ui/36-koonj-tls.sh` | 1 | **New.** Validates and writes listeners |
| `deploy/docker/koonj-ui/Dockerfile` | 0, 1 | New files, port 443, health check, cleanup |
| `koonj-ui/nginx.conf` | 0 | Forwarded headers |
| `koonj-ui/src/auth/` | 2 | Message when sign-in needs HTTPS |
| `deploy/docker/docker-compose.yml` | 0, 1, 2, 3, 5 | New settings, health check, overridable URLs |
| `deploy/docker/docker-compose.tls.yml` | 1, 2 | **New.** HTTPS overlay |
| `deploy/docker/docker-compose.tls-internal.yml` | 5 | **New.** Internal TLS overlay |
| `deploy/docker/rabbitmq/30-koonj-tls.conf` | 5 | **New.** TLS listener |
| `.github/scripts/test-keycloak-tls.sh` | 2 | **New.** Keycloak HTTPS and redirect URI checks |
| `.github/scripts/test-internal-tls.sh` | 5 | **New.** Checks that every client uses TLS and rejects an untrusted CA |
| `koonj-notification-worker/.../application.yml` | 5 | RabbitMQ CA |
| `.github/scripts/test-koonj-ui.sh` | 0, 1 | **New.** HTTP and HTTPS checks for the UI image |
| `deploy/docker/.env.example` | All | New settings, with comments |
| `deploy/keycloak/koonj-realm.json` | 2 | HTTP and HTTPS redirect URIs |
| `deploy/scripts/tls/generate-dev-certs.sh` | 1 | **New.** Development certificates |
| `deploy/docker/docker-compose.ca.yml` | 3 | **New.** Private CA overlay |
| `.github/scripts/test-ca-bundle.sh` | 3 | **New.** CA checks for the Java images |
| `deploy/docker/koonj-java-entrypoint.sh` | 3 | **New.** Truststore setup |
| `deploy/docker/{koonj-server,koonj-notification-worker,koonj-fuse}/Dockerfile` | 3 | Use the new entrypoint |
| `koonj-server/.../application.yml` | 0, 4, 5 | Forwarded headers, TLS settings, RabbitMQ CA |
| `koonj-server/.../security/SecurityConfiguration.java` | 0 | Disable Spring's HSTS |
| `koonj-server/.../security/ServerTlsConfiguration.java` | 4 | **New.** HTTPS connector |
| `koonj-assembly/assembly/assembly.xml` | 0, 1, 3, 5 | Package all new files |
| `koonj-assembly/assembly/cli-bundle.xml` | 1, 3, 5 | Package overlays, `30-koonj-tls.conf` and the certificate script |
| `.github/workflows/ci.yml` | 0, 1, 3, 5 | File checks, Compose checks, TLS smoke test |
| `.gitignore` | 1 | Certificates and keys |
| `docs/guide/DEPLOYMENT-GUIDE.md` | All | See below |

There are no database, REST API, permission or MCP tool changes.

## Testing

| Check | `http` | `both` | `redirect` |
|---|---|---|---|
| `http://…/` | 200 | 200 | 308 to HTTPS |
| `https://…/` | Refused | 200 | 200 |
| `/healthz` on port 80 | 200 | 200 | 200 |
| HSTS header | Never | Never | Only on HTTPS, when configured |
| `X-Forwarded-Proto` at the API | `http` | Matches the request | `https` |
| MCP stream and 256 MB connector upload | Works | Works on both | Works on HTTPS |

- **CI smoke test:** start the UI image in each mode with generated certificates and a stub API, then run the checks above. Also check that a missing file, a mismatched key, an invalid mode and HSTS in `both` mode each stop startup. TLS 1.1 must be refused.
- **Compose:** run `config -q` for the base file and each overlay, in both the ZIP and the CLI bundle.
- **Server and worker:** `mvn -pl koonj-server,koonj-notification-worker -am test`.
- **Manual:** sign in, invite a user, and archive and recall a file in each mode, using disposable storage. Use `localhost` for HTTP sign-in. From another machine, check that the HTTP console shows the HTTPS message and that an API client works over HTTP. Repeat with a non-default HTTPS port and behind an external TLS proxy.
- **Upgrade:** start the new version with an unchanged HTTP `.env` and an existing database.

## Documentation

Add an "HTTP and HTTPS" section to the deployment guide that covers:

- Choosing a mode, with a complete `.env` example for each, and the limits of `both`. State that browser sign-in over HTTP is supported on `localhost` only, while API clients can use HTTP from anywhere.
- Certificate formats, file permissions and renewal.
- Using an external load balancer. Keep `KOONJ_TLS_MODE=http`, since `redirect` behind a proxy that ends TLS causes a redirect loop, and set `KOONJ_TRUSTED_PROXIES`.
- Moving an existing install from HTTP to `both` to `redirect`, including the Keycloak steps.
- Private CAs, and TLS for PostgreSQL and RabbitMQ.
- Troubleshooting: mixed content, issuer mismatch, invalid redirect URI, CORS and untrusted certificates.

Update the Security Checklist to recommend `redirect` mode, and the settings tables with the new variables.

## Rollout and rollback

1. Upgrade with `KOONJ_TLS_MODE=http` and confirm nothing has changed.
2. Add certificates and the Keycloak redirect URIs. Switch to `both`, with the HTTPS Keycloak URL.
3. Move clients, MCP configurations and bookmarks to HTTPS.
4. Switch to `redirect`.
5. Turn on HSTS last, starting with a short lifetime.

To roll back, remove the overlay and restore the HTTP URLs. Browsers that received HSTS keep refusing HTTP until it expires, or until they receive `max-age=0` over HTTPS, which is why it comes last.

## Suggested PRs

1. `fix: respect forwarded protocol and port` (Phase 0)
2. `feat: serve the console over HTTP and HTTPS` (Phase 1)
3. `feat: support HTTPS sign-in with Keycloak` (Phase 2, same release as Phase 1)
4. `feat: trust private certificate authorities` (Phase 3)
5. `feat: add direct HTTPS to the server` (Phase 4)
6. `feat: support TLS for PostgreSQL and RabbitMQ` (Phase 5)

Each PR includes its own settings, packaging, CI checks and documentation.

## Decisions

1. **HTTP browser sign-in is supported on `localhost` only.** API clients can use HTTP from anywhere. Remote browsers use HTTPS (see Phase 2).
2. **Keycloak keeps its own hostname or port.** It is not served under the console, so existing installs keep their Keycloak setup.
3. **The server can serve HTTPS directly (Phase 4).** It is for JAR installs, so Docker Compose does not expose its settings.
