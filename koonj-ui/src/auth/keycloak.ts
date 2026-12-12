import Keycloak from 'keycloak-js'

const roles = ['KOONJ_ADMIN', 'KOONJ_OPERATOR', 'KOONJ_VIEWER'] as const
export type KoonjRole = typeof roles[number]
const socialProviders = ['google', 'github'] as const
export type SocialProvider = typeof socialProviders[number]

/**
 * Social sign-in shortcuts the deployment has enabled in Keycloak. The browser cannot ask Keycloak which identity
 * providers are enabled, so operators list them in runtime config (KOONJ_IDENTITY_PROVIDERS) or at build time.
 * An empty list hides the shortcuts.
 */
export function configuredProviders(
  runtime = globalThis.window?.KOONJ_CONFIG?.identityProviders,
  build = import.meta.env.VITE_KEYCLOAK_IDENTITY_PROVIDERS,
): SocialProvider[] {
  const requested = runtime ?? (build ?? '').split(',')
  const aliases = new Set(requested.map(alias => alias.trim().toLowerCase()))
  return socialProviders.filter(provider => aliases.has(provider))
}

export interface AuthUser {
  id: string
  name: string
  email: string | null
  roles: KoonjRole[]
}

export type AuthState =
  // 'insecure': the page is on plain HTTP outside localhost, where browsers disable the crypto sign-in needs.
  | { status: 'loading' | 'anonymous' | 'insecure' | 'error'; user: null }
  | { status: 'authenticated'; user: AuthUser }

const keycloak = new Keycloak({
  url: globalThis.window?.KOONJ_CONFIG?.keycloakUrl || import.meta.env.VITE_KEYCLOAK_URL || 'http://localhost:8180',
  realm: import.meta.env.VITE_KEYCLOAK_REALM || 'koonj',
  clientId: import.meta.env.VITE_KEYCLOAK_CLIENT_ID || 'koonj-ui',
})

let state: AuthState = { status: 'loading', user: null }
let initialization: Promise<void> | undefined
const subscribers = new Set<() => void>()

function publish(next: AuthState) {
  state = next
  for (const listener of subscribers) listener()
}

function publishSession() {
  const claims = keycloak.tokenParsed
  if (!keycloak.authenticated || !claims?.sub) {
    publish({ status: 'anonymous', user: null })
    return
  }
  const email = typeof claims.email === 'string' ? claims.email : null
  const name = typeof claims.name === 'string' ? claims.name
    : typeof claims.preferred_username === 'string' ? claims.preferred_username : email ?? 'Koonj user'
  const userRoles = roles.filter(role => keycloak.hasRealmRole(role) || keycloak.hasResourceRole(role, 'koonj-server'))
  publish({ status: 'authenticated', user: { id: claims.sub, name, email, roles: userRoles } })
}

export function subscribeToAuth(listener: () => void) {
  subscribers.add(listener)
  return () => { subscribers.delete(listener) }
}

export const getAuthState = () => state

export function initializeAuth() {
  if (!window.isSecureContext) {
    publish({ status: 'insecure', user: null })
    return Promise.resolve()
  }
  initialization ??= keycloak.init({
    onLoad: 'check-sso',
    flow: 'standard',
    pkceMethod: 'S256',
    silentCheckSsoRedirectUri: window.location.origin + '/silent-check-sso.html',
    silentCheckSsoFallback: false,
  }).then(publishSession).catch(() => publish({ status: 'error', user: null }))
  return initialization
}

keycloak.onAuthLogout = publishSession
keycloak.onAuthRefreshSuccess = publishSession

export const login = () => keycloak.login()
export const loginWithProvider = (provider: SocialProvider) => keycloak.login({ idpHint: provider })
export const register = () => keycloak.register()
export const logout = () => keycloak.logout({ redirectUri: window.location.origin + '/' })

export async function accessToken(minValidity: number) {
  if (!keycloak.authenticated) return undefined
  try {
    await keycloak.updateToken(minValidity)
    return keycloak.token
  } catch {
    // The adapter already clears invalid refresh tokens. Clear an expired
    // session on refresh transport failures as well so sign-in can recover it.
    keycloak.clearToken()
    return undefined
  }
}
