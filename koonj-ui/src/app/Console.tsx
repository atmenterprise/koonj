import { Fragment, lazy, Suspense, useEffect, useRef, useState, type CSSProperties } from 'react'
import DashboardPage from '../modules/home/DashboardPage'
import StorageBrowserPage from '../modules/catalog/StorageBrowserPage'
import { Topbar } from './Topbar'
import { ProfileMenu, themes, type Theme } from './ProfileMenu'
import type { Project } from '../api/services/projectService'
import { NotificationPopup } from '../shared/notifications/NotificationPopup'
import { useActivityNotifications } from '../shared/notifications/ActivityNotifications'
import { usePermissions } from '../auth/WorkspacePermissions'
import { useAuth } from '../auth/AuthProvider'
import { Button, Icon } from '../shared/ui/primitives'
import { Tooltip, TooltipProvider } from '../components/ui/tooltip'
import { cn } from '../lib/utils'
import { LoadingRows } from '../shared/ui/feedback'

const AuditLogPage = lazy(() => import('../modules/activity/AuditLogPage'))
const AutomationPage = lazy(() => import('../modules/automation/AutomationPage'))
const InsightsPage = lazy(() => import('../modules/insights/InsightsPage'))
const StorageStatusPage = lazy(() => import('../modules/storage/StorageStatusPage'))
const AdminPage = lazy(() => import('../modules/admin/AdminPage'))
const IntegrationPage = lazy(() => import('../modules/integration/IntegrationPage'))
const ManagementPage = lazy(() => import('../modules/management/ManagementPage'))
const SettingsPage = lazy(() => import('../modules/settings/SettingsPage'))
const BillingPage = lazy(() => import('../modules/billing/BillingPage'))
const SupportPage = lazy(() => import('../modules/support/SupportPage'))

import { ConnectionHealthWatcher } from '../modules/storage/ConnectionHealthWatcher'
import { ProjectSettings } from '../modules/admin/ProjectSettings'

const pages = [
  { path: '/Home', title: 'Home', icon: 'home', access: [] },
  { path: '/explorer', title: 'Catalog', icon: 'folder', access: ['CATALOG_VIEW'] },
  { path: '/insights', title: 'Insights', icon: 'thermometer', access: ['CATALOG_VIEW'] },
  { path: '/activities', title: 'Activity log', shortTitle: 'Activity', icon: 'activity', access: ['ACTIVITY_VIEW'] },
  { path: '/automation', title: 'Automation', icon: 'clock', access: ['ACTIVITY_VIEW', 'POLICY_MANAGE'] },
  { path: '/storage', title: 'Storage Status', shortTitle: 'Storage', icon: 'drive', access: ['STORAGE_VIEW'] },
  { path: '/management', title: 'Management', icon: 'server', access: ['STORAGE_MANAGE', 'POLICY_MANAGE'] },
  { path: '/projects', title: 'Projects', icon: 'projects', access: [] },
  { path: '/integration', title: 'Integration', icon: 'link', access: [] },
  { path: '/admin', title: 'Administration', shortTitle: 'Admin', icon: 'layers', access: ['OBSERVABILITY_VIEW', 'PERMISSIONS_MANAGE'] },
  // Billing and Support open from the account menu rather than the sidebar navigation.
  { path: '/billing', title: 'Billing', icon: 'billing', access: [], menu: true },
  { path: '/support', title: 'Support', icon: 'support', access: [], menu: true },
  { path: '/settings', title: 'Settings', icon: 'settings', access: [], menu: true },
] as const
const shortcutLabel = /Mac|iPhone|iPad/.test(globalThis.navigator?.platform ?? '') ? '⌘B' : 'Ctrl+B'
const browserLocation = () => window.location.pathname + window.location.search
function currentLocation() {
  const location = browserLocation()
  if (window.location.pathname.toLowerCase().replace(/\/+$/, '') !== '/admin') return location
  const params = new URLSearchParams(window.location.search)
  if (params.get('section') === 'projects') return '/projects'
  if (params.get('section') === 'notifications') return '/integration?section=notifications'
  if (params.get('section') === 'mcp') return '/integration?section=mcp'
  if (params.get('section') === 'api') return '/integration?section=api'
  if (params.get('section') === 'storage') return '/management'
  if (params.get('section') !== 'activity') return location
  const job = params.get('job')
  return job ? '/activities?' + new URLSearchParams({ job }) : '/activities'
}

export default function Console({ project, projects, onProjectSwitch, refreshMemberships }: {
  project: Project; projects: Project[]; onProjectSwitch: (id: string) => void; refreshMemberships: () => void
}) {
  const [location, setLocation] = useState(currentLocation)
  const [collapsed, setCollapsed] = useState(() => localStorage.getItem('koonj-sidebar') === 'collapsed')
  const [theme, setTheme] = useState<Theme>(() => {
    const preference = localStorage.getItem('koonj-theme')
    return themes.find(option => option.id === preference)?.id ?? 'classic'
  })
  const { can } = usePermissions()
  const { hasRole, user } = useAuth()
  const { notify } = useActivityNotifications()
  const deniedLocation = useRef<string | undefined>(undefined)
  const canViewActivity = can('ACTIVITY_VIEW')
  const canView = (item: typeof pages[number]) => !item.access.length || item.access.some(can)
    || (item.path === '/admin' && hasRole('KOONJ_ADMIN'))
  const [path, query] = location.split('?')
  const params = new URLSearchParams(query)
  const page = pages.find(item => item.path.toLowerCase() === path.toLowerCase().replace(/\/+$/, '')) ?? pages[0]
  const pageAllowed = canView(page)

  useEffect(() => {
    if (pageAllowed) {
      deniedLocation.current = undefined
      return
    }
    if (deniedLocation.current === location) return
    deniedLocation.current = location
    notify({ tone: 'error', title: 'Access denied', detail: 'Insufficient permissions for this action' })
    window.history.replaceState(null, '', '/Home')
    setLocation('/Home')
  }, [location, notify, pageAllowed])

  useEffect(() => {
    const changed = () => {
      const canonical = currentLocation()
      if (canonical !== browserLocation()) window.history.replaceState(null, '', canonical)
      setLocation(canonical)
    }
    changed()
    window.addEventListener('popstate', changed)
    return () => window.removeEventListener('popstate', changed)
  }, [])
  useEffect(() => { document.title = page.title + ' · Koonj' }, [page.title])
  useEffect(() => {
    document.documentElement.dataset.theme = theme
    localStorage.setItem('koonj-theme', theme)
  }, [theme])

  function toggleSidebar() {
    setCollapsed(previous => {
      localStorage.setItem('koonj-sidebar', previous ? 'expanded' : 'collapsed')
      return !previous
    })
  }
  useEffect(() => {
    // Ctrl/⌘ + B toggles the sidebar, as in most editors; ignored while typing.
    function onKey(event: KeyboardEvent) {
      if (event.key.toLowerCase() !== 'b' || !(event.metaKey || event.ctrlKey) || event.altKey || event.shiftKey) return
      const target = event.target as HTMLElement | null
      if (target?.closest('input, textarea, select, [contenteditable="true"]')) return
      event.preventDefault()
      toggleSidebar()
    }
    window.addEventListener('keydown', onKey)
    return () => window.removeEventListener('keydown', onKey)
  }, [])

  function navigate(next: string, options?: { keepScroll?: boolean }) {
    if (next === location) return
    window.history.pushState(null, '', next)
    setLocation(next)
    if (!options?.keepScroll) window.scrollTo(0, 0)
  }

  return <TooltipProvider delayDuration={200}><div style={{ '--sidebar-width': collapsed ? '60px' : '240px' } as CSSProperties}
    className={cn('app-shell min-h-dvh md:grid md:grid-cols-[var(--sidebar-width)_minmax(0,1fr)]', collapsed && 'sidebar-collapsed')}>
    <a className="skip-link" href="#main-content">Skip to content</a>
    <aside className="app-sidebar relative flex flex-col border-b border-border bg-sidebar md:sticky md:top-0 md:h-dvh md:border-r md:border-b-0">
      <div className={cn('group/brand relative flex h-14 shrink-0 items-center gap-1 px-3 md:px-3', collapsed && 'md:justify-center md:px-0')}>
        <a className={cn('brand flex min-w-0 flex-1 items-center gap-2.5 rounded-md px-1 py-1 transition-opacity',
          collapsed && 'md:flex-none md:group-hover/brand:opacity-0 md:group-has-[button:focus-visible]/brand:opacity-0')}
          href="/Home" aria-label="Koonj home" onClick={event => {
            if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) return
            event.preventDefault()
            navigate('/Home')
          }}>
          <span className="size-7 shrink-0 bg-[url('/img/koonj-mark.svg')] bg-contain bg-center bg-no-repeat" aria-hidden="true" />
          <span className={cn('grid min-w-0 leading-tight', collapsed && 'md:hidden')}>
            <strong className="text-[15px] font-semibold tracking-tight">Koonj</strong>
            <small className="truncate text-[11px] text-muted-foreground">Storage Explorer</small>
          </span>
        </a>
        <Tooltip content={<span className="flex items-center gap-2">{collapsed ? 'Expand sidebar' : 'Collapse sidebar'}
          <kbd className="rounded border border-current/30 px-1 font-sans text-[10px] opacity-80">{shortcutLabel}</kbd></span>} side="right">
          <Button icon="sidebar" variant="quiet" size="icon" aria-expanded={!collapsed} aria-controls="main-navigation"
            aria-label={collapsed ? 'Expand sidebar' : 'Collapse sidebar'} onClick={toggleSidebar}
            className={cn('hidden md:inline-flex', collapsed
              ? 'md:absolute md:inset-0 md:m-auto md:opacity-0 md:group-hover/brand:opacity-100 md:focus-visible:opacity-100'
              : 'text-muted-foreground')} />
        </Tooltip>
      </div>
      <div className="min-h-0 overflow-y-auto px-3 pb-2 md:flex-1 md:pt-3 md:pb-3">
        <p className={cn('mb-1.5 hidden px-2 text-[11px] font-medium text-muted-foreground md:block', collapsed && 'md:hidden')}>Workspace</p>
        <nav id="main-navigation" aria-label="Main navigation" className="flex flex-wrap gap-1 md:grid md:gap-0.5">
          {pages.filter(item => canView(item) && !('menu' in item)).map(item => <Fragment key={item.path}>
            <Tooltip content={item.title} disabled={!collapsed}>
              <a href={item.path} aria-label={item.title} aria-current={page === item ? 'page' : undefined}
                className={cn('nav-link group flex h-8 items-center gap-2.5 rounded-md px-2 text-[13px] font-medium whitespace-nowrap text-muted-foreground transition-colors hover:bg-subtle hover:text-foreground aria-[current=page]:bg-subtle aria-[current=page]:text-foreground',
                  collapsed && 'md:justify-center md:px-0')}
                onClick={event => {
                  if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey) return
                  event.preventDefault()
                  navigate(item.path)
                }}>
                <Icon name={item.icon} size={16} className="opacity-80 group-aria-[current=page]:opacity-100" />
                <span className={cn('nav-text truncate', collapsed && 'md:hidden')}>
                  {'shortTitle' in item ? <><span className="hidden md:inline">{item.title}</span><span className="md:hidden">{item.shortTitle}</span></> : item.title}
                </span>
              </a>
            </Tooltip>
            {item.path === '/integration' && <hr className="my-2 hidden border-border md:block" />}
          </Fragment>)}
        </nav>
      </div>
      <div className={cn('hidden shrink-0 border-t border-border p-2 md:block', collapsed && 'md:flex md:justify-center')}>
        <ProfileMenu variant="sidebar" collapsed={collapsed} theme={theme} onThemeChange={setTheme} navigate={navigate} />
      </div>
    </aside>
    <div className="app-body flex min-w-0 flex-col">
      <Topbar title={page.title} pages={pages.filter(canView)} navigate={navigate} theme={theme}
        onThemeChange={setTheme} canViewActivity={canViewActivity} project={project} projects={projects} onProjectSwitch={onProjectSwitch} />
      <main id="main-content" className="main-content mx-auto w-full max-w-[1440px] flex-1 px-4 pt-6 pb-12 outline-none sm:px-6 lg:px-8 lg:pt-8" tabIndex={-1}>
        {!pageAllowed ? null : page.path === '/explorer' ? <StorageBrowserPage key={location} initialConnection={params.get('endpoint')} initialEntry={params.get('entry')}
            initialPath={params.get('path')} navigate={navigate} />
          : page.path === '/activities' ? <Suspense fallback={<LoadingRows label="Loading activity" />}>
            <AuditLogPage key={location} initialJob={params.get('job')} navigate={navigate} />
          </Suspense>
          : page.path === '/automation' ? <Suspense fallback={<LoadingRows label="Loading automation" />}>
            <AutomationPage query={query ?? ''} navigate={navigate} />
          </Suspense>
          : page.path === '/integration' ? <Suspense fallback={<LoadingRows label="Loading integrations" />}>
            <IntegrationPage section={params.get('section')} navigate={navigate} projectId={project.id} />
          </Suspense>
          : page.path === '/projects' ? <ProjectSettings projectCount={projects.length} canConfigureChannels={hasRole('KOONJ_ADMIN')}
            canEnableConnectors={can('CONNECTOR_ENABLE')} project={project}
            refreshMemberships={refreshMemberships} projects={projects} onProjectSwitch={onProjectSwitch} />
          : page.path === '/admin' ? <Suspense fallback={<LoadingRows label="Loading administration" />}>
            <AdminPage section={params.get('section')} navigate={navigate} />
          </Suspense>
          : page.path === '/management' ? <Suspense fallback={<LoadingRows label="Loading management" />}>
            <ManagementPage section={params.get('section')} edit={params.get('edit')} navigate={navigate} />
          </Suspense>
          : page.path === '/insights' ? <Suspense fallback={<LoadingRows label="Loading insights" />}>
            <InsightsPage query={query ?? ''} navigate={navigate} />
          </Suspense>
          : page.path === '/storage' ? <Suspense fallback={<LoadingRows label="Loading storage status" />}>
            <StorageStatusPage />
          </Suspense>
          : page.path === '/settings' ? <Suspense fallback={<LoadingRows label="Loading settings" />}>
            <SettingsPage section={params.get('section')} navigate={navigate} />
          </Suspense>
          : page.path === '/billing' ? <Suspense fallback={<LoadingRows label="Loading billing" />}>
            <BillingPage />
          </Suspense>
          : page.path === '/support' ? <Suspense fallback={<LoadingRows label="Loading support" />}>
            <SupportPage navigate={navigate} projectId={project.id} />
          </Suspense>
          : user?.roles.length ? <DashboardPage navigate={navigate} project={project} />
          : <ProjectSettings projectCount={projects.length} canConfigureChannels={hasRole('KOONJ_ADMIN')}
            canEnableConnectors={can('CONNECTOR_ENABLE')} project={project} refreshMemberships={refreshMemberships} />}
      </main>
    </div>
    <ConnectionHealthWatcher navigate={navigate} />
    <NotificationPopup navigate={canViewActivity ? navigate : undefined} />
  </div></TooltipProvider>
}
