import { useEffect, useId, useMemo, useRef, useState, type KeyboardEvent } from 'react'
import { useCatalogSnapshot, useCatalogLocations, useTransferJobs } from '../api/hooks/queries'
import { jobLabels, operationLabels } from '../api/mappers'
import type { Project } from '../api/services/projectService'
import type { TransferJobDTO } from '../api/types'
import { useActivityNotifications } from '../shared/notifications/ActivityNotifications'
import { notificationPresentation } from '../shared/notifications/NotificationPopup'
import { useAuth } from '../auth/AuthProvider'
import { ProfileRoles } from '../auth/ProfileRoles'
import { SettingsDialog } from '../modules/settings/SettingsDialog'
import { usePermissions } from '../auth/WorkspacePermissions'
import type { Navigate } from '../shared/ui/feedback'
import { useQueries } from '@tanstack/react-query'
import { catalogMetadataOptions } from '../modules/catalog/catalogMetadata'
import { catalogSearchResults } from '../modules/catalog/catalogSearchResults'
import { Icon, type IconName } from '../shared/ui/primitives'
import {
  DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuRadioGroup, DropdownMenuRadioItem, DropdownMenuSeparator,
  DropdownMenuSub, DropdownMenuSubContent, DropdownMenuSubTrigger, DropdownMenuTrigger,
} from '../components/ui/dropdown-menu'
import { Popover, PopoverContent, PopoverTrigger } from '../components/ui/popover'
import { Select, SelectContent, SelectGroup, SelectItem, SelectLabel, SelectTrigger, SelectValue } from '../components/ui/select'

type SearchPage = { path: string; title: string; icon: IconName }
type Result = { title: string; detail: string; icon: IconName; href: string }

export const themes = [
  { id: 'classic', label: 'Classic', background: '#ffffff', accent: '#18181b' },
  { id: 'professional', label: 'Professional', background: '#ffffff', accent: '#1e3a8a' },
  { id: 'light', label: 'Light', background: '#ffffff', accent: '#e9edf2' },
  { id: 'dark', label: 'Dark', background: '#09090b', accent: '#fafafa' },
  { id: 'sepia', label: 'Sepia', background: '#fbfaf7', accent: '#37352f' },
] as const
export type Theme = typeof themes[number]['id']

function GlobalSearch({ pages, navigate, jobs }: { pages: SearchPage[]; navigate: Navigate; jobs: TransferJobDTO[] }) {
  const id = useId()
  const input = useRef<HTMLInputElement>(null)
  const [open, setOpen] = useState(false)
  const [query, setQuery] = useState('')
  const [selected, setSelected] = useState(-1)
  const term = query.trim().replace(/^\/+/, '').toLowerCase()
  const { can } = usePermissions()
  const browseCatalog = can('CATALOG_VIEW')
  const searching = open && !!term
  const locations = useCatalogLocations(browseCatalog)
  const files = useCatalogSnapshot(undefined, searching && browseCatalog)
  const endpoints = browseCatalog ? locations.data ?? [] : []
  const metadata = useQueries({
    queries: searching ? endpoints.map(endpoint => catalogMetadataOptions(endpoint.id)) : [],
    combine: queries => ({
      entries: queries.map(result => result.data),
      loading: queries.some(result => result.isPending),
      failed: queries.some(result => result.isError),
    }),
  })
  const catalog = useMemo(() => {
    if (!searching || !browseCatalog) return { files: [], folders: [] }
    const entries = new Map(endpoints.flatMap((endpoint, index) => {
      const values = metadata.entries[index]
      return values ? [[endpoint.id, values] as const] : []
    }))
    return catalogSearchResults(files.data ?? [], endpoints, entries, value => value.toLowerCase().includes(term))
  }, [searching, browseCatalog, endpoints, files.data, metadata.entries, term])
  const match = (value: string) => value.toLowerCase().includes(term)
  const groups = open ? [
    { title: 'Workspace pages', results: pages.filter(page => match(page.title + ' Workspace Koonj')).map(page => ({
      title: page.title, detail: 'Workspace', icon: page.icon, href: page.path,
    })) },
    ...(searching ? [
      { title: 'Storage endpoints', results: endpoints.filter(location => match(
        [location.name, location.id, location.providerType, location.bucket, location.role].join(' ')))
        .map(location => ({ title: location.name, detail: location.providerType, icon: 'server' as const,
          href: '/explorer?' + new URLSearchParams({ endpoint: location.id }) })) },
      { title: 'Folders', results: catalog.folders },
      { title: 'Files', results: catalog.files },
      { title: 'Activities', results: jobs.filter(job => [job.id, operationLabels[job.operation], jobLabels[job.status],
        job.details ?? '', job.triggeredBy ?? '', ...job.requestedPaths].some(match))
        .map(job => ({ title: operationLabels[job.operation], detail: job.id, icon: 'activity' as const,
          href: '/activities?' + new URLSearchParams({ job: job.id }) })) },
    ] : []),
  ].filter(group => group.results.length) : []
  const resultLimit = 25
  const visibleGroups = groups.map(group => ({ ...group, results: group.results.slice(0, resultLimit) }))
  const results = visibleGroups.flatMap(group => group.results)
  const loading = searching && browseCatalog && (locations.isPending || files.isPending || metadata.loading)
  const incomplete = searching && browseCatalog && (locations.isError || files.isError || metadata.failed)
  const active = results[selected]

  useEffect(() => {
    const shortcut = (event: globalThis.KeyboardEvent) => {
      if (event.key.toLowerCase() === 'k' && (event.metaKey || event.ctrlKey) && !document.querySelector('dialog[open]')) {
        event.preventDefault()
        input.current?.focus()
        setOpen(true)
      }
    }
    window.addEventListener('keydown', shortcut)
    return () => window.removeEventListener('keydown', shortcut)
  }, [])

  useEffect(() => {
    if (active) document.getElementById(id + '-' + selected)?.scrollIntoView({ block: 'nearest' })
  }, [active?.href, id, selected])

  function choose(result: Result) {
    setOpen(false)
    setQuery('')
    setSelected(-1)
    input.current?.blur()
    document.getElementById('main-content')?.focus({ preventScroll: true })
    navigate(result.href)
  }

  function onKeyDown(event: KeyboardEvent<HTMLInputElement>) {
    if (event.key === 'Escape' && open) {
      event.preventDefault()
      setOpen(false)
      setSelected(-1)
    }
    if (event.key === 'ArrowDown' || event.key === 'ArrowUp') {
      event.preventDefault()
      setOpen(true)
      if (results.length) setSelected(event.key === 'ArrowDown'
        ? (selected + 1) % results.length : selected <= 0 ? results.length - 1 : selected - 1)
    }
    if (open && event.key === 'Enter' && (active ?? results[0])) {
      event.preventDefault()
      choose(active ?? results[0])
    }
  }

  return <div className="global-search">
    <div className="search global-search-field">
      <Icon name="search" size={16} />
      <input ref={input} type="search" role="combobox" aria-label="Search workspace" aria-expanded={open}
        aria-controls={open ? id : undefined} aria-autocomplete="list" aria-keyshortcuts="Control+K Meta+K"
        aria-activedescendant={open && active ? id + '-' + selected : undefined}
        placeholder="Search files, metadata, workspace pages…" value={query} onFocus={() => setOpen(true)} onClick={() => setOpen(true)}
        onBlur={() => { setOpen(false); setSelected(-1) }} onKeyDown={onKeyDown}
        onChange={event => { setQuery(event.target.value); setOpen(true); setSelected(-1) }} />
      {!query && <kbd aria-hidden="true">{/Mac/.test(navigator.platform) ? '⌘ K' : 'Ctrl K'}</kbd>}
    </div>
    {open && <div className="topbar-popover search-popover">
      <div id={id} role="listbox" aria-label="Workspace search results">
        {visibleGroups.map(group => <div key={group.title} role="group" aria-label={group.title}>
          <div className="popover-label" aria-hidden="true">{group.title}</div>
          {group.results.map(result => {
            const index = results.indexOf(result)
            return <div key={result.href} id={id + '-' + index} role="option" aria-selected={selected === index} className="search-result"
              onMouseDown={event => event.preventDefault()} onClick={() => choose(result)}>
              <Icon name={result.icon} size={17} /><span><strong>{result.title}</strong><small>{result.detail}</small></span>
              <Icon name="arrow" size={14} />
            </div>
          })}
        </div>)}
      </div>
      {loading && <p className="search-no-results" role="status">Searching the catalog…</p>}
      {!loading && !incomplete && !results.length && <p className="search-no-results" role="status">No matches found.</p>}
      {groups.some(group => group.results.length > resultLimit) &&
        <p className="search-no-results">Showing the first {resultLimit} matches per category. Refine your search to narrow the results.</p>}
    </div>}
  </div>
}

function ProfileMenu({ theme, onThemeChange, onSettings }: {
  theme: Theme; onThemeChange: (theme: Theme) => void; onSettings: () => void
}) {
  const { user, logout } = useAuth()
  const { notify } = useActivityNotifications()
  const [pending, setPending] = useState(false)
  const openSettings = useRef(false)
  if (!user) return null
  const initials = user.name.split(/\s+/).filter(Boolean).slice(0, 2).map(part => part[0]?.toUpperCase()).join('') || <Icon name="user" size={15} />
  return <DropdownMenu>
    <DropdownMenuTrigger asChild>
      <button type="button" aria-label="User profile" title="User profile"
        className="profile-trigger flex h-8 max-w-full min-w-0 items-center gap-2 rounded-full py-0.5 pr-2.5 pl-0.5 text-[13px] font-medium outline-none transition-colors hover:bg-subtle focus-visible:ring-2 focus-visible:ring-ring/60 data-[state=open]:bg-subtle">
        <span className="grid size-7 shrink-0 place-items-center rounded-full bg-gradient-to-br from-tone-blue-bg to-tone-purple-bg text-[11px] font-semibold text-tone-blue-fg ring-1 ring-border">{initials}</span>
        <span className="profile-name hidden truncate lg:inline">{user.name}</span>
        <Icon name="down" size={14} className="hidden text-muted-foreground lg:inline" />
      </button>
    </DropdownMenuTrigger>
    <DropdownMenuContent align="end" className="w-64" onCloseAutoFocus={event => {
      if (!openSettings.current) return
      event.preventDefault()
      openSettings.current = false
      onSettings()
    }}>
      <div className="px-2 pt-1.5 pb-2">
        <strong className="block truncate text-[13px] font-semibold">{user.name}</strong>
        {user.email && <p className="truncate text-xs text-muted-foreground">{user.email}</p>}
        <div className="mt-2.5 flex flex-wrap items-center gap-1.5"><span className="sr-only">Workspace roles</span><ProfileRoles roles={user.roles} /></div>
      </div>
      <DropdownMenuSeparator />
      <DropdownMenuSub>
        <DropdownMenuSubTrigger>
          <Icon name="layers" size={16} /><span>Theme</span>
          <span className="ml-auto text-xs text-muted-foreground">{themes.find(option => option.id === theme)?.label}</span>
        </DropdownMenuSubTrigger>
        <DropdownMenuSubContent className="w-44" aria-label="Choose a theme">
          <DropdownMenuRadioGroup value={theme} onValueChange={value => onThemeChange(value as Theme)}>
            {themes.map(option => <DropdownMenuRadioItem key={option.id} value={option.id}>
              <span className="size-3.5 shrink-0 rounded-full ring-1 ring-border" aria-hidden="true"
                style={{ background: `linear-gradient(135deg, ${option.background} 50%, ${option.accent} 50%)` }} />
              {option.label}
            </DropdownMenuRadioItem>)}
          </DropdownMenuRadioGroup>
        </DropdownMenuSubContent>
      </DropdownMenuSub>
      <DropdownMenuItem aria-haspopup="dialog" onSelect={() => { openSettings.current = true }}>
        <Icon name="settings" size={16} />Settings
      </DropdownMenuItem>
      <DropdownMenuSeparator />
      <DropdownMenuItem disabled={pending} onSelect={() => {
        setPending(true)
        void logout().catch(() => notify({ tone: 'error', title: 'Logout failed', detail: 'Try again.' }))
          .finally(() => setPending(false))
      }}><Icon name="logout" size={16} />Logout</DropdownMenuItem>
    </DropdownMenuContent>
  </DropdownMenu>
}

function NotificationsMenu({ canViewActivity, navigate }: { canViewActivity: boolean; navigate: Navigate }) {
  const [open, setOpen] = useState(false)
  const { notices, markRead } = useActivityNotifications()
  const unread = notices.filter(notice => !notice.read).length
  const alerts = notices.slice().reverse()
  return <Popover open={open} onOpenChange={setOpen}>
    <PopoverTrigger asChild>
      <button type="button" aria-label={`Notifications (${unread} unread)`} title={`Notifications (${unread} unread)`}
        className="relative grid size-8 place-items-center rounded-md text-muted-foreground outline-none transition-colors hover:bg-subtle hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60 data-[state=open]:bg-subtle data-[state=open]:text-foreground">
        <Icon name="bell" size={17} />
        {unread > 0 && <span aria-hidden="true"
          className="absolute -top-0.5 -right-0.5 grid h-4 min-w-4 place-items-center rounded-full bg-tone-red-fg px-1 text-[10px] font-semibold text-white ring-2 ring-background">{unread}</span>}
      </button>
    </PopoverTrigger>
    <PopoverContent aria-label={`Notifications (${unread} unread)`} className="w-[min(380px,calc(100vw-24px))] overflow-hidden p-0">
      <div className="flex items-center justify-between border-b border-border px-4 py-3">
        <h2 className="text-sm font-semibold">Notifications</h2>
        {unread > 0 && <span className="text-xs text-muted-foreground">{unread} unread</span>}
      </div>
      <div className="notifications max-h-[min(60vh,420px)] overflow-y-auto">
        {alerts.length ? alerts.map(notice => {
          const { icon, tile, label } = notificationPresentation[notice.tone]
          const jobId = canViewActivity ? notice.jobId : undefined
          const detailId = notice.detail ? `notification-detail-${notice.id}` : undefined
          return <button type="button" className={notice.read ? 'notification' : 'notification notification-unread'} key={notice.id}
            aria-label={`${notice.read ? '' : 'Unread. '}${label}: ${notice.title}. ${jobId ? 'View activity' : 'View notification'}`}
            aria-describedby={detailId}
            onClick={() => {
              markRead(notice.id, !jobId)
              setOpen(false)
              if (jobId) navigate('/activities?' + new URLSearchParams({ job: jobId }))
            }}>
            <span className={`icon-tile ${tile}`}><Icon name={icon} size={14} /></span>
            <span className="notification-text"><strong>{notice.title}</strong>
              {notice.detail && <small id={detailId}>{notice.detail}</small>}</span>
            <Icon name={jobId ? 'chevron' : 'external'} size={14} />
          </button>
        }) : <div className="flex flex-col items-center gap-2 px-4 py-10 text-center">
          <span className="grid size-9 place-items-center rounded-full bg-subtle text-muted-foreground"><Icon name="bell" size={16} /></span>
          <p className="text-[13px] text-muted-foreground">No notifications yet.</p>
        </div>}
      </div>
    </PopoverContent>
  </Popover>
}

export function Topbar({ title, pages, navigate, theme, onThemeChange, canViewActivity, project, projects, onProjectSwitch }: {
  title: string; pages: SearchPage[]; navigate: Navigate; theme: Theme; onThemeChange: (theme: Theme) => void; canViewActivity: boolean
  project: Project; projects: Project[]; onProjectSwitch: (id: string) => void
}) {
  const [settingsOpen, setSettingsOpen] = useState(false)
  const jobHistory = useTransferJobs(canViewActivity)
  const { syncJobs } = useActivityNotifications()
  useEffect(() => {
    if (canViewActivity && jobHistory.data) syncJobs(jobHistory.data)
  }, [canViewActivity, jobHistory.data, syncJobs])
  const jobs = canViewActivity ? jobHistory.data ?? [] : []
  return <><header className="topbar sticky top-0 z-20 grid grid-cols-[minmax(0,1fr)_auto] items-center gap-x-2 gap-y-2 border-b border-border bg-background/85 px-4 py-2 backdrop-blur-md supports-[backdrop-filter]:bg-background/70 sm:px-6 md:h-14 md:grid-cols-[minmax(120px,1fr)_minmax(0,2.2fr)_auto] md:gap-x-4 md:py-0 lg:px-8">
    <nav className="flex min-w-0 items-center gap-1.5 text-[13px] whitespace-nowrap text-muted-foreground" aria-label="Breadcrumb">
      <span className="truncate" title={project.name}>{project.name}</span>
      <span aria-hidden="true" className="text-border">/</span>
      <strong className="shrink-0 font-medium text-foreground" aria-current="page">{title}</strong>
    </nav>
    <div className="col-span-2 row-start-2 md:col-span-1 md:row-start-auto md:mx-auto md:w-full md:max-w-[560px]">
      <GlobalSearch pages={pages} navigate={navigate} jobs={jobs} />
    </div>
    <div className="col-start-2 row-start-1 flex min-w-0 items-center justify-end gap-1.5 md:col-start-auto md:row-start-auto">
      <Select value={project.id} onValueChange={onProjectSwitch}>
        <SelectTrigger aria-label="Active project" title={project.name} className="topbar-project mr-1 w-[min(180px,38vw)]">
          <span className="flex min-w-0 items-center gap-2">
            <span className="grid size-4 shrink-0 place-items-center rounded bg-primary text-[9px] font-semibold text-primary-foreground" aria-hidden="true">
              {project.name.trim().charAt(0).toUpperCase()}
            </span>
            <SelectValue />
          </span>
        </SelectTrigger>
        <SelectContent align="end">
          <SelectGroup>
            <SelectLabel>Projects</SelectLabel>
            {projects.map(item => <SelectItem key={item.id} value={item.id}>{item.name}</SelectItem>)}
          </SelectGroup>
        </SelectContent>
      </Select>
      <NotificationsMenu canViewActivity={canViewActivity} navigate={navigate} />
      <ProfileMenu theme={theme} onThemeChange={onThemeChange} onSettings={() => setSettingsOpen(true)} />
    </div>
  </header>
    {settingsOpen && <SettingsDialog onClose={() => setSettingsOpen(false)} />}
  </>
}
