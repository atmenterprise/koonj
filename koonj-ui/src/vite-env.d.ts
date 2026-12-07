/// <reference types="vite/client" />

interface ImportMetaEnv {
  readonly VITE_API_BASE_URL?: string
  readonly VITE_KEYCLOAK_URL?: string
  readonly VITE_KEYCLOAK_REALM?: string
  readonly VITE_KEYCLOAK_CLIENT_ID?: string
  /** Comma-separated Keycloak identity provider aliases shown on the sign-in page, e.g. `google,github`. */
  readonly VITE_KEYCLOAK_IDENTITY_PROVIDERS?: string
}

interface ImportMeta {
  readonly env: ImportMetaEnv
}

interface Window {
  readonly KOONJ_CONFIG?: { readonly keycloakUrl?: string; readonly identityProviders?: readonly string[] }
}
