import { useEffect, useRef, useState, type ReactNode } from 'react'
import { useActivityNotifications } from '../shared/notifications/ActivityNotifications'
import { NotificationPopup } from '../shared/notifications/NotificationPopup'
import { ApiPageState } from '../shared/ui/ApiPageState'
import { Button } from '../shared/ui/primitives'
import { useAuth } from './AuthProvider'
import { configuredProviders, type SocialProvider } from './keycloak'

const providerLabels: Record<SocialProvider, string> = { google: 'Continue with Google', github: 'Continue with GitHub' }

export function AuthGate({ children }: { children: ReactNode }) {
  const auth = useAuth()
  const { notify } = useActivityNotifications()
  const [redirecting, setRedirecting] = useState(false)
  const providers = configuredProviders()
  const unavailable = auth.status === 'error'
  const insecure = auth.status === 'insecure'
  const issue = unavailable ? 'Sign-in service unavailable' : null
  const lastIssue = useRef<string | null>(null)
  useEffect(() => {
    if (issue && issue !== lastIssue.current) notify({
      tone: 'error', title: issue, detail: 'Koonj could not connect to the sign-in service.',
    })
    lastIssue.current = issue
  }, [issue, notify])

  if (auth.status === 'authenticated') return children

  if (auth.status === 'loading') {
    return <main className="grid min-h-dvh place-items-center p-6"><ApiPageState loadingLabel="Checking your session" /></main>
  }
  async function redirect(action: () => Promise<void>) {
    setRedirecting(true)
    try {
      await action()
    } catch {
      notify({ tone: 'error', title: 'Could not reach the sign-in service', detail: 'Try again.' })
    } finally {
      setRedirecting(false)
    }
  }

  return <><main className="relative grid min-h-dvh grid-rows-[1fr_auto_1fr] place-items-center overflow-hidden bg-background px-6 pb-[max(24px,env(safe-area-inset-bottom))]">
    <div aria-hidden="true" className="pointer-events-none absolute inset-0 bg-[url('/img/atm-banner-16x9-clean.jpg')] bg-cover bg-[70%_center] opacity-[.18] dark:opacity-[.12]" />
    <div aria-hidden="true" className="pointer-events-none absolute inset-0 bg-gradient-to-b from-background/40 via-background/80 to-background" />
    <div aria-hidden="true" className="pointer-events-none absolute inset-0 [background-image:linear-gradient(var(--border)_1px,transparent_1px),linear-gradient(90deg,var(--border)_1px,transparent_1px)] [background-size:48px_48px] [mask-image:radial-gradient(ellipse_at_center,black_10%,transparent_65%)] opacity-60" />
    <section className="relative row-start-2 w-[min(100%,400px)] rounded-2xl border border-border bg-surface/90 p-8 text-center shadow-pop backdrop-blur-sm sm:p-10" aria-labelledby="auth-title">
      <span className="mx-auto mb-5 block size-12 bg-[url('/img/koonj-mark.svg')] bg-contain bg-center bg-no-repeat" aria-hidden="true" />
      <h1 id="auth-title" className="text-2xl font-semibold tracking-tight">Welcome to Koonj</h1>
      {insecure && <p className="mt-2 text-sm text-muted-foreground">Signing in needs a secure connection. Open Koonj using its https:// address, or ask your administrator for it.</p>}
      {!issue && !insecure && <p className="mt-2 text-sm text-muted-foreground">Sign in to browse storage, archive files, and track transfers.</p>}
      {!insecure && <div className="mt-7 grid gap-2">
        {unavailable ? <Button size="lg" variant="primary" icon="retry" onClick={() => window.location.reload()}>Try again</Button>
            : <>
              <Button size="lg" variant="primary" icon="user" disabled={redirecting} onClick={() => void redirect(auth.login)}>Sign In</Button>
              <Button size="lg" disabled={redirecting} onClick={() => void redirect(auth.register)}>Create Account</Button>
            </>}
      </div>}
      {auth.status === 'anonymous' && providers.length > 0 && <>
        <div className="my-6 flex items-center gap-3 text-xs text-muted-foreground" role="separator">
          <span className="h-px flex-1 bg-border" />or<span className="h-px flex-1 bg-border" />
        </div>
        <div className={providers.length > 1 ? 'grid gap-2 sm:grid-cols-2' : 'grid gap-2'}>
          {providers.map(provider => <Button key={provider} size="lg" disabled={redirecting}
            onClick={() => void redirect(() => auth.loginWithProvider(provider))}>{providerLabels[provider]}</Button>)}
        </div>
      </>}
    </section>
    <footer className="relative row-start-3 self-end text-xs text-muted-foreground">© {new Date().getFullYear()} Apps That Matter</footer>
  </main><NotificationPopup /></>
}
