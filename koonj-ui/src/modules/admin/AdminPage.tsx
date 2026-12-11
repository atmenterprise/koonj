import { useEffect, useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { ConnectorSettings } from './ConnectorSettings'
import { RolePermissionSettings } from './RolePermissionSettings'
import { adminService, type ObservabilitySettings, type TelemetrySignal } from '../../api/services/adminService'
import type { ServerTelemetryDTO } from '../../api/types'
import { cn } from '../../lib/utils'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { LoadingRows, type Navigate } from '../../shared/ui/feedback'
import {
  Card, PageHeader, SectionHeading, SectionLayout, StatStrip, StatusDot, linkHandler, toneSoft, type SectionNavItem,
} from '../../shared/ui/layout'
import { Badge, Icon, bytes, count, duration, percent, relativeTime, time, type IconName } from '../../shared/ui/primitives'

type Section = 'overview' | 'telemetry' | 'connectors' | 'permissions'
const sectionInfo: Record<Section, { title: string; description: string }> = {
  overview: { title: 'System status', description: 'Health of Koonj Server and the services it depends on. Refreshes every 10 seconds.' },
  telemetry: { title: 'Observability', description: 'Koonj exports logs, metrics and traces over OTLP. OpenObserve provides search and dashboards.' },
  connectors: { title: 'Connectors', description: 'Install, upgrade and remove the storage connectors that projects can enable.' },
  permissions: { title: 'Access control', description: 'Choose what each Koonj role can do. Changes apply across every project.' },
}

const components: Record<string, { label: string; detail: string; icon: IconName }> = {
  db: { label: 'PostgreSQL', detail: 'Catalog, jobs and settings', icon: 'layers' },
  rabbit: { label: 'RabbitMQ', detail: 'Transfer and notification queues', icon: 'bolt' },
  diskSpace: { label: 'Server filesystem', detail: 'Free space for logs and staging', icon: 'drive' },
  ping: { label: 'Application heartbeat', detail: 'Koonj Server is responding', icon: 'activity' },
  livenessState: { label: 'Liveness', detail: 'Process is running correctly', icon: 'retry' },
  readinessState: { label: 'Readiness', detail: 'Accepting requests', icon: 'check' },
  mail: { label: 'Mail server', detail: 'Outgoing email', icon: 'mail' },
  ssl: { label: 'TLS certificates', detail: 'Certificate validity', icon: 'shield' },
}
type HealthTone = 'green' | 'red' | 'yellow' | 'neutral'
const healthTone = (health: string): HealthTone => health === 'UP' ? 'green' : health === 'DOWN' || health === 'OUT_OF_SERVICE' ? 'red'
  : health === 'UNKNOWN' ? 'neutral' : 'yellow'
const healthLabel = (health: string) => ({ UP: 'Operational', DOWN: 'Down', OUT_OF_SERVICE: 'Out of service', UNKNOWN: 'Unknown' })[health] ?? health

const samples = 30
/** Keeps the last few heap readings so the overview can draw a trend without a metrics backend. */
function useHeapHistory(data?: ServerTelemetryDTO) {
  const [history, setHistory] = useState<{ at: string; used: number; committed: number }[]>([])
  useEffect(() => {
    if (!data) return
    setHistory(previous => previous.at(-1)?.at === data.sampledAt ? previous
      : [...previous, { at: data.sampledAt, used: data.heapUsedBytes, committed: data.heapCommittedBytes }].slice(-samples))
  }, [data])
  return history
}

function Sparkline({ values, max, label }: { values: number[]; max: number; label: string }) {
  if (values.length < 2) return <div className="grid h-14 place-items-center text-xs text-muted-foreground">Collecting samples…</div>
  const offset = samples - values.length
  const coords = values.map((value, index) => [(index + offset) / (samples - 1) * 100, 40 - value / Math.max(1, max) * 36])
  const line = coords.map(([x, y]) => `${x},${y}`).join(' ')
  return <svg role="img" aria-label={label} viewBox="0 0 100 40" preserveAspectRatio="none" className="h-14 w-full overflow-visible text-tone-blue-fg">
    <polygon points={`${coords[0][0]},40 ${line} ${coords.at(-1)![0]},40`} className="fill-current opacity-10" />
    <polyline points={line} fill="none" stroke="currentColor" strokeWidth="1.5" vectorEffect="non-scaling-stroke" strokeLinejoin="round" />
  </svg>
}

function StatusBanner({ server, fetching }: { server: ServerTelemetryDTO; fetching: boolean }) {
  const tone = healthTone(server.health)
  const problems = Object.values(server.components ?? {}).filter(status => status !== 'UP').length
  const title = tone === 'green' ? 'All systems operational' : tone === 'red' ? 'Service disruption' : 'Partially degraded'
  return <section aria-live="polite" className={cn('flex flex-wrap items-center gap-4 rounded-[var(--radius)] p-5 ring-1', toneSoft[tone])}>
    <span className="grid size-10 place-items-center rounded-full bg-surface/70"><Icon name={tone === 'green' ? 'done' : 'warning'} size={20} /></span>
    <div className="grid min-w-0 flex-1 gap-0.5">
      <h2 className="text-base font-semibold tracking-tight">{title}</h2>
      <p className="text-[13px] opacity-90">{problems ? `${count(problems)} ${problems === 1 ? 'component needs' : 'components need'} attention.` : 'Every health check is passing.'}
        {' '}Instance <code className="text-xs">{server.instance}</code></p>
    </div>
    <span className="flex items-center gap-2 text-xs opacity-90"><StatusDot tone={tone === 'neutral' ? 'neutral' : tone} pulse={fetching} />
      Checked {time(server.sampledAt)}</span>
  </section>
}

function Overview({ navigate, canManagePermissions }: { navigate: Navigate; canManagePermissions: boolean }) {
  const telemetry = useQuery({ queryKey: ['admin', 'telemetry'], meta: { errorTitle: 'Could not load server telemetry' },
    queryFn: ({ signal }) => adminService.getTelemetry(signal), refetchInterval: 10_000 })
  const observability = useQuery({ queryKey: ['admin', 'observability'], queryFn: ({ signal }) => adminService.getObservability(signal),
    meta: { inlineError: true } })
  const history = useHeapHistory(telemetry.data)
  if (telemetry.isError && !telemetry.data) return <ApiPageState loadingLabel="Loading server telemetry" error={telemetry.error}
    retry={() => void telemetry.refetch()} retrying={telemetry.isFetching} />
  if (!telemetry.data) return <ApiPageState loadingLabel="Loading server telemetry" />

  const server = telemetry.data
  const heapShare = percent(server.heapUsedBytes, server.heapCommittedBytes)
  const entries = Object.entries(server.components ?? {}).sort(([left], [right]) =>
    (components[left] ? 0 : 1) - (components[right] ? 0 : 1) || left.localeCompare(right))
  const shortcuts = [
    ...(canManagePermissions ? [{ href: '/admin?section=permissions', label: 'Role permissions', detail: 'What administrators, operators and viewers can do', icon: 'shield' as const }] : []),
    { href: '/integration?section=notifications', label: 'Alerts & channels', detail: 'Route failures and quota warnings to email or chat', icon: 'bell' as const },
    { href: '/management', label: 'Storage connections', detail: 'Add, test and scan storage locations', icon: 'server' as const },
    { href: '/projects', label: 'Projects & members', detail: 'Invite people and manage project access', icon: 'users' as const },
  ]

  return <>
    <StatusBanner server={server} fetching={telemetry.isFetching} />
    {telemetry.isError && <p role="alert" className="text-[13px] text-error">Showing the last successful reading. The latest check failed.</p>}
    <StatStrip className="mb-0" label="Runtime" items={[
      { id: 'uptime', label: 'Uptime', value: duration(server.uptimeSeconds), icon: 'clock', hint: `since ${relativeTime(Date.parse(server.sampledAt) - server.uptimeSeconds * 1000)}` },
      { id: 'heap', label: 'JVM heap', value: bytes(server.heapUsedBytes), icon: 'layers', tone: heapShare > 85 ? 'red' : 'blue',
        hint: `${Math.round(heapShare)}% of ${bytes(server.heapCommittedBytes)} committed` },
      { id: 'threads', label: 'Live threads', value: count(server.livePlatformThreads), icon: 'activity' },
      { id: 'cpu', label: 'Processors', value: count(server.availableProcessors), icon: 'bolt', hint: `Java ${server.javaVersion}` },
    ]} />
    <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(280px,340px)]">
      <div className="grid min-w-0 gap-6">
        <Card title="Components" description="Health checks reported by Koonj Server." flush>
          <ul className="grid sm:grid-cols-2">{entries.map(([name, status]) => {
            const info = components[name] ?? { label: name, detail: 'Health check', icon: 'server' as const }
            const tone = healthTone(status)
            return <li key={name} className="flex items-center gap-3 border-b border-divider px-5 py-3 sm:odd:border-r">
              <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground"><Icon name={info.icon} size={15} /></span>
              <span className="grid min-w-0 flex-1"><strong className="truncate text-[13px] font-medium">{info.label}</strong>
                <span className="truncate text-xs text-muted-foreground">{info.detail}</span></span>
              <Badge tone={tone} dot>{healthLabel(status)}</Badge>
            </li>
          })}</ul>
        </Card>
        <Card title="Heap usage" description={`Last ${samples} readings while this page is open.`}>
          <Sparkline values={history.map(sample => sample.used)} max={Math.max(...history.map(sample => sample.committed), 1)} label="JVM heap used over time" />
          <div className="mt-2 flex justify-between text-xs text-muted-foreground tabular-nums">
            <span>{history.length ? time(history[0].at) : ''}</span><span>{bytes(server.heapUsedBytes)} used now</span>
          </div>
        </Card>
      </div>
      <aside className="grid min-w-0 gap-6" aria-label="Administration overview">
        <TelemetrySummary observability={observability.data} loading={observability.isPending} failed={observability.isError} navigate={navigate} />
        <Card title="Admin shortcuts" flush>
          <ul>{shortcuts.map(item => <li key={item.href}>
            <a href={item.href} onClick={linkHandler(item.href, navigate)} className="group flex items-center gap-3 px-5 py-2.5 transition-colors hover:bg-surface-muted">
              <span className="grid size-7 place-items-center rounded-md border border-border text-muted-foreground group-hover:text-foreground"><Icon name={item.icon} size={14} /></span>
              <span className="grid min-w-0 flex-1"><span className="text-[13px] font-medium">{item.label}</span>
                <span className="truncate text-xs text-muted-foreground">{item.detail}</span></span>
              <Icon name="chevron" size={14} className="text-muted-foreground" />
            </a>
          </li>)}</ul>
        </Card>
      </aside>
    </div>
  </>
}

const signals: { id: TelemetrySignal; title: string; description: string; icon: IconName }[] = [
  { id: 'logs', title: 'Logs', icon: 'files', description: 'Search application and infrastructure events.' },
  { id: 'metrics', title: 'Metrics', icon: 'activity', description: 'Explore runtime metrics and trends.' },
  { id: 'traces', title: 'Traces', icon: 'link', description: 'Inspect request spans and latency across services.' },
]

function observeUrl(base: string, organization: string, page: TelemetrySignal | 'dashboards') {
  const url = new URL(base)
  const path = url.pathname.replace(/\/+$/, '')
  url.pathname = (path.endsWith('/web') ? path : path + '/web') + '/' + page
  url.searchParams.set('org_identifier', organization)
  return url.href
}

function TelemetrySummary({ observability, loading, failed, navigate }: {
  observability?: ObservabilitySettings; loading: boolean; failed: boolean; navigate: Navigate
}) {
  return <Card title="Telemetry export" flush
    footer={<a href="/admin?section=telemetry" onClick={linkHandler('/admin?section=telemetry', navigate)} className="font-medium text-foreground hover:underline">Open observability</a>}>
    {loading ? <LoadingRows label="Loading telemetry settings" /> : failed || !observability
      ? <p className="px-5 py-4 text-[13px] text-muted-foreground">Telemetry settings are unavailable.</p>
      : <ul className="divide-y divide-divider">{signals.map(signal => {
        const enabled = observability.exporters[signal.id]
        return <li key={signal.id} className="flex items-center gap-3 px-5 py-2.5 text-[13px]">
          <Icon name={signal.icon} size={14} className="text-muted-foreground" />
          <span className="flex-1">{signal.title}</span>
          <Badge tone={enabled ? 'green' : 'neutral'} dot>{enabled ? 'Exporting' : 'Off'}</Badge>
        </li>
      })}</ul>}
  </Card>
}

function Observability() {
  const observability = useQuery({ queryKey: ['admin', 'observability'],
    queryFn: ({ signal }) => adminService.getObservability(signal),
    meta: { errorTitle: 'Could not load observability settings' } })
  if (observability.isError) return <ApiPageState error={observability.error} loadingLabel="Loading observability settings"
    retry={() => void observability.refetch()} retrying={observability.isFetching} />
  if (!observability.data) return <ApiPageState loadingLabel="Loading observability settings" />

  const { openObserveUrl, organization, exporters } = observability.data
  const external = (href: string, label: string) => <a href={href} target="_blank" rel="noopener noreferrer"
    className="inline-flex h-7 items-center gap-1.5 rounded-md border border-border bg-surface px-2 text-xs font-medium shadow-xs hover:bg-subtle">
    {label}<Icon name="external" size={13} /><span className="sr-only">(opens in a new tab)</span></a>
  return <>
    <Card title="OpenObserve" description={openObserveUrl ? <>Organization <code className="text-xs">{organization}</code></>
      : <>Set <code className="text-xs">KOONJ_OPENOBSERVE_URL</code> to the browser-accessible OpenObserve URL to enable these links.</>}
      actions={openObserveUrl && external(observeUrl(openObserveUrl, organization, 'dashboards'), 'Open dashboards')} />
    <ul className="grid gap-4 md:grid-cols-3">{signals.map(signal => {
      const enabled = exporters[signal.id]
      return <li key={signal.id} className="panel flex flex-col gap-3 p-4">
        <div className="flex items-center justify-between">
          <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground"><Icon name={signal.icon} size={15} /></span>
          <Badge tone={enabled ? 'green' : 'neutral'} dot>{enabled ? 'Export enabled' : 'Export disabled'}</Badge>
        </div>
        <div><h3 className="text-sm font-semibold">{signal.title}</h3><p className="mt-1 text-[13px] text-muted-foreground">{signal.description}</p></div>
        {openObserveUrl && <div className="mt-auto">{external(observeUrl(openObserveUrl, organization, signal.id), 'Open ' + signal.title.toLowerCase())}</div>}
      </li>
    })}</ul>
  </>
}

export default function AdminPage({ section, navigate }: { section: string | null; navigate: Navigate }) {
  const { can } = usePermissions()
  const observe = can('OBSERVABILITY_VIEW')
  const manage = can('PERMISSIONS_MANAGE')
  const install = can('CONNECTOR_INSTALL')
  const items: SectionNavItem<Section>[] = [
    ...(observe ? [{ id: 'overview' as const, label: 'Overview', icon: 'home' as const, href: '/admin' },
      { id: 'telemetry' as const, label: 'Observability', icon: 'activity' as const, href: '/admin?section=telemetry' }] : []),
    ...(install ? [{ id: 'connectors' as const, label: 'Connectors', icon: 'layers' as const, href: '/admin?section=connectors' }] : []),
    ...(manage ? [{ id: 'permissions' as const, label: 'Access control', icon: 'shield' as const, href: '/admin?section=permissions' }] : []),
  ]
  const legacy = section === 'servers' ? 'overview' : section
  const active = items.find(item => item.id === legacy) ?? items[0]
  if (!active) return null
  return <>
    <PageHeader title="Administration" description="Monitor Koonj, investigate telemetry, manage storage connectors and control what each role can do." />
    <SectionLayout label="Administration sections" items={items} active={active.id} navigate={navigate}>
      <SectionHeading title={sectionInfo[active.id].title} description={sectionInfo[active.id].description} />
      {active.id === 'overview' && <Overview navigate={navigate} canManagePermissions={manage} />}
      {active.id === 'telemetry' && <Observability />}
      {active.id === 'connectors' && <ConnectorSettings />}
      {active.id === 'permissions' && <RolePermissionSettings />}
    </SectionLayout>
  </>
}
