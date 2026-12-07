# =============================================================================
# Koonj UI — Dockerfile
# =============================================================================
# Serves the pre-built static UI assets through Nginx with reverse proxy
# to the API server.  The Nginx config template is rendered at startup
# with envsubst so the API upstream is configurable per deployment.
# =============================================================================
FROM nginx:stable-alpine

LABEL maintainer="Koonj <atmenterprise23@gmail.com>"
LABEL org.opencontainers.image.title="koonj-ui"
LABEL org.opencontainers.image.description="Koonj Catalog UI"

# ── Runtime dependencies ────────────────────────────────────────────────────
RUN apk add --no-cache curl

# ── Remove default site ─────────────────────────────────────────────────────
RUN rm -f /etc/nginx/conf.d/default.conf

# ── Nginx configuration template ────────────────────────────────────────────
COPY default.conf.template /etc/nginx/templates/default.conf.template

# ── Runtime config.js (KOONJ_KEYCLOAK_URL, KOONJ_IDENTITY_PROVIDERS) ────────
COPY 40-koonj-config.sh /docker-entrypoint.d/40-koonj-config.sh
RUN chmod 0755 /docker-entrypoint.d/40-koonj-config.sh

# ── Static assets ───────────────────────────────────────────────────────────
COPY --chown=nginx:nginx . /usr/share/nginx/html/
# Remove non-web files that were copied alongside assets
RUN rm -f /usr/share/nginx/html/Dockerfile \
          /usr/share/nginx/html/default.conf.template \
          /usr/share/nginx/html/40-koonj-config.sh

# ── Environment defaults (overridable at runtime) ───────────────────────────
# KOONJ_API_UPSTREAM: the Docker Compose service name or external host
ENV KOONJ_API_UPSTREAM="koonj-server:8080"
# KOONJ_KEYCLOAK_URL: public Keycloak URL written to config.js at startup
ENV KOONJ_KEYCLOAK_URL=""
# KOONJ_IDENTITY_PROVIDERS: Keycloak social providers shown on the sign-in page (google,github); empty hides them
ENV KOONJ_IDENTITY_PROVIDERS=""

EXPOSE 80

HEALTHCHECK --interval=15s --timeout=3s --start-period=5s --retries=3 \
  CMD curl -sf http://localhost:80/ || exit 1
