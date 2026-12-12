import { renderToStaticMarkup } from 'react-dom/server'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'

const auth = vi.hoisted(() => ({ status: 'insecure' }))
const init = vi.hoisted(() => vi.fn(() => Promise.resolve(false)))
vi.mock('keycloak-js', () => ({ default: class { init = init } }))
vi.mock('./AuthProvider', () => ({ useAuth: () => auth }))
vi.mock('../shared/notifications/ActivityNotifications', () => ({ useActivityNotifications: () => ({ notify: vi.fn() }) }))
vi.mock('../shared/notifications/NotificationPopup', () => ({ NotificationPopup: () => null }))

const location = { origin: 'http://koonj.test' }

describe('signing in outside a secure context', () => {
  beforeEach(() => { vi.resetModules(); init.mockClear() })
  afterEach(() => vi.unstubAllGlobals())

  it('does not contact Keycloak when the browser disables the crypto PKCE needs', async () => {
    vi.stubGlobal('window', { isSecureContext: false, location })
    const { initializeAuth, getAuthState } = await import('./keycloak')
    await initializeAuth()
    expect(getAuthState().status).toBe('insecure')
    expect(init).not.toHaveBeenCalled()
  })
  it('checks the session on HTTPS and localhost', async () => {
    vi.stubGlobal('window', { isSecureContext: true, location })
    const { initializeAuth, getAuthState } = await import('./keycloak')
    await initializeAuth()
    expect(getAuthState().status).toBe('anonymous')
    expect(init).toHaveBeenCalledOnce()
  })
  it('explains that HTTPS is needed instead of offering sign-in', async () => {
    const { AuthGate } = await import('./AuthGate')
    auth.status = 'insecure'
    const insecure = renderToStaticMarkup(<AuthGate>private</AuthGate>)
    expect(insecure).toContain('https://')
    expect(insecure).not.toContain('<button')
    expect(insecure).not.toContain('private')
    auth.status = 'anonymous'
    expect(renderToStaticMarkup(<AuthGate>private</AuthGate>)).toContain('Sign In')
  })
})
