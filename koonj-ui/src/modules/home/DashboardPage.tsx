import { useState } from 'react'
import { useQuery } from '@tanstack/react-query'
import { useCatalogLocations, useConnectionHealth, useCatalogSnapshot, useStorageLocations, useStorageUsage, useTransferJobs } from '../../api/hooks/queries'
import { dashboardSummary, isActiveJob, isObjectStorage, operationLabels, connectorLabel } from '../../api/mappers'
import { mcpService } from '../../api/services/mcpService'
import type { TransferJobDTO } from '../../api/types'
import { useAuth } from '../../auth/AuthProvider'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { Tooltip } from '../../components/ui/tooltip'
import { cn } from '../../lib/utils'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { JobStatusBadge, LoadingRows, type Navigate } from '../../shared/ui/feedback'
import { Card, EmptyState, PageHeader, StatStrip, StatusDot, linkHandler, toneSoft } from '../../shared/ui/layout'
import { Button, Icon, Progress, bytes, count, date, percent, relativeTime, time, type IconName } from '../../shared/ui/primitives'
import { useCatalogFavorites } from '../catalog/catalogFavorites'
import { connectionBadge } from '../storage/connectionHealth'
import { summarizeUsage } from '../storage/storageUsage'
import { QuickAccess } from './QuickAccess'
import { StaleDataCard } from './StaleDataCard'

const operationStyle = {
  ARCHIVE: { icon: 'upload', tone: 'yellow' },
  RECALL: { icon: 'download', tone: 'blue' },
  SCAN: { icon: 'scan', tone: 'neutral' },
} as const
const newestFirst = (left: TransferJobDTO, right: TransferJobDTO) => Date.parse(right.createdAt) - Date.parse(left.createdAt)

function ActivityFeed({ jobs, nameOf, navigate }: { jobs: TransferJobDTO[]; nameOf: (id: string | null) => string; navigate: Navigate }) {
  const recent = [...jobs].sort(newestFirst).slice(0, 6)
  return <Card title="Recent activity" description="Scans, archives and recalls in this project." flush
    actions={<Button size="sm" variant="quiet" onClick={() => navigate('/activities')}>View all <Icon name="arrow" size={13} /></Button>}>
    {recent.length ? <ul className="divide-y divide-divider">{recent.map(job => {
      const style = operationStyle[job.operation]
      const href = '/activities?' + new URLSearchParams({ job: job.id })
      const running = isActiveJob(job)
      const route = job.targetConnectionId ? `${nameOf(job.sourceConnectionId)} → ${nameOf(job.targetConnectionId)}` : nameOf(job.sourceConnectionId)
      return <li key={job.id}>
        <a href={href} onClick={linkHandler(href, navigate)}
          className="grid grid-cols-[auto_minmax(0,1fr)_auto] items-center gap-x-3 gap-y-2 px-5 py-3 transition-colors hover:bg-surface-muted">
          <span className={cn('grid size-8 place-items-center rounded-lg ring-1', toneSoft[style.tone])}><Icon name={style.icon} size={15} /></span>
          <span className="grid min-w-0 gap-0.5">
            <span className="flex min-w-0 items-center gap-2 text-[13px]">
              <strong className="font-medium">{operationLabels[job.operation]}</strong>
              <span className="truncate text-muted-foreground">{route}</span>
            </span>
            <span className="flex items-center gap-1.5 text-xs text-muted-foreground">
              <Tooltip content={`${date(job.createdAt)} · ${time(job.createdAt)}`} side="top">
                <time dateTime={job.createdAt}>{relativeTime(job.createdAt)}</time>
              </Tooltip>
              <span aria-hidden="true">·</span>
              <span className="tabular-nums">{count(job.totalFiles)} {job.operation === 'SCAN' ? 'entries' : 'files'}</span>
              {job.transferredBytes > 0 && <><span aria-hidden="true">·</span><span>{bytes(job.transferredBytes)}</span></>}
            </span>
          </span>
          <JobStatusBadge status={job.status} />
          {running && job.totalFiles > 0 && <div className="col-start-2 col-end-4 flex items-center gap-3">
            <div className="flex-1"><Progress label={`${operationLabels[job.operation]} progress`} value={percent(job.processedFiles, job.totalFiles)} /></div>
            <span className="text-xs text-muted-foreground tabular-nums">{Math.round(percent(job.processedFiles, job.totalFiles))}%</span>
          </div>}
        </a>
      </li>
    })}</ul> : <EmptyState icon="activity" title="No activity yet">Scans, archives and recalls you start will show up here as they run.</EmptyState>}
  </Card>
}

function StorageLocations({ navigate }: { navigate: Navigate }) {
  const locations = useStorageLocations()
  const usage = useStorageUsage()
  const health = useConnectionHealth()
  const states = new Map(health.data?.map(status => [status.connectionId, status.state]))
  const summary = locations.data && usage.data ? summarizeUsage(locations.data, usage.data) : undefined
  const total = summary ? summary.mounted.sizeBytes + summary.object.sizeBytes : 0
  const failure = locations.error ?? usage.error
  return <Card title="Storage" flush
    actions={<Button size="sm" variant="quiet" onClick={() => navigate('/storage')}>Details <Icon name="arrow" size={13} /></Button>}>
    {failure ? <div className="flex items-center justify-between gap-3 px-5 py-4 text-[13px] text-error">
      <span>Storage usage could not be loaded.</span>
      <Button size="sm" icon="retry" onClick={() => { void locations.refetch(); void usage.refetch() }}>Retry</Button>
    </div> : !summary ? <LoadingRows label="Loading storage" /> : <>
      <div className="grid gap-3 px-5 py-4">
        <div className="flex items-baseline justify-between gap-2">
          <span className="text-[13px] text-muted-foreground">Cataloged</span>
          <strong className="text-lg font-semibold tracking-tight tabular-nums">{bytes(total)}</strong>
        </div>
        <div className="flex h-2 gap-0.5 overflow-hidden rounded-full bg-subtle" aria-hidden="true">
          {total > 0 && <>
            <span className="bg-track" style={{ width: `${percent(summary.mounted.sizeBytes, total)}%` }} />
            <span className="bg-tone-blue-fg/70" style={{ width: `${percent(summary.object.sizeBytes, total)}%` }} />
          </>}
        </div>
        <dl className="flex flex-wrap gap-x-5 gap-y-1 text-xs text-muted-foreground">
          <div className="flex items-center gap-1.5"><i className="size-2 rounded-sm bg-track" /><dt>Local and NAS</dt><dd className="font-medium text-foreground">{bytes(summary.mounted.sizeBytes)}</dd></div>
          <div className="flex items-center gap-1.5"><i className="size-2 rounded-sm bg-tone-blue-fg/70" /><dt>Object storage</dt><dd className="font-medium text-foreground">{bytes(summary.object.sizeBytes)}</dd></div>
        </dl>
      </div>
      {locations.data!.length ? <ul className="divide-y divide-divider border-t border-border">{locations.data!.slice(0, 5).map(location => {
        const stored = summary.locations.get(location.id)?.stored
        const href = '/explorer?' + new URLSearchParams({ endpoint: location.id })
        const badge = connectionBadge(location.active, states.get(location.id))
        return <li key={location.id}>
          <a href={href} onClick={linkHandler(href, navigate)} className="flex items-center gap-3 px-5 py-2.5 transition-colors hover:bg-surface-muted">
            <Icon name={isObjectStorage(location) ? 'cloud' : 'drive'} size={15} className="text-muted-foreground" />
            <span className="grid min-w-0 flex-1">
              <span className="truncate text-[13px] font-medium">{location.name}</span>
              <span className="truncate text-xs text-muted-foreground">{connectorLabel(location)}</span>
            </span>
            <span className="text-xs text-muted-foreground tabular-nums">{stored ? bytes(stored.sizeBytes) : '—'}</span>
            <Tooltip content={badge.label} side="top">
              <span className="grid size-4 place-items-center"><StatusDot tone={badge.tone} />
                <span className="sr-only">{badge.label}</span></span>
            </Tooltip>
          </a>
        </li>
      })}</ul> : <p className="border-t border-border px-5 py-4 text-[13px] text-muted-foreground">No storage locations yet.</p>}
    </>}
  </Card>
}

type Step = { id: string; title: string; detail: string; done: boolean; href?: string; action?: string }

/** Onboarding checklist that hides itself once every step is done or the user dismisses it. */
function GettingStarted({ steps, navigate, storageKey }: { steps: Step[]; navigate: Navigate; storageKey: string }) {
  const [dismissed, setDismissed] = useState(() => localStorage.getItem(storageKey) === 'dismissed')
  const done = steps.filter(step => step.done).length
  if (dismissed || !steps.length || done === steps.length) return null
  return <Card title="Get started" description={`${done} of ${steps.length} complete`}
    actions={<Button size="icon" variant="quiet" icon="close" aria-label="Dismiss getting started"
      onClick={() => { localStorage.setItem(storageKey, 'dismissed'); setDismissed(true) }} />}>
    <Progress label="Getting started progress" value={percent(done, steps.length)} />
    <ol className="mt-4 grid gap-1">{steps.map(step => <li key={step.id}
      className={cn('flex items-start gap-3 rounded-lg p-2', !step.done && 'hover:bg-surface-muted')}>
      <Icon name={step.done ? 'done' : 'todo'} size={17} className={step.done ? 'mt-px text-positive' : 'mt-px text-muted-foreground'} />
      <span className="grid min-w-0 flex-1 gap-0.5">
        <span className={cn('text-[13px] font-medium', step.done && 'text-muted-foreground line-through decoration-border')}>{step.title}</span>
        {!step.done && <span className="text-xs leading-relaxed text-muted-foreground">{step.detail}</span>}
      </span>
      {!step.done && step.href && <Button size="sm" onClick={() => navigate(step.href!)}>{step.action ?? 'Open'}</Button>}
    </li>)}</ol>
  </Card>
}

function Shortcuts({ navigate, items }: { navigate: Navigate; items: { href: string; label: string; detail: string; icon: IconName }[] }) {
  if (!items.length) return null
  return <Card title="Shortcuts" flush>
    <ul className="grid">{items.map(item => <li key={item.href}>
      <a href={item.href} onClick={linkHandler(item.href, navigate)}
        className="group flex items-center gap-3 px-5 py-2.5 transition-colors hover:bg-surface-muted">
        <span className="grid size-7 place-items-center rounded-md border border-border bg-surface text-muted-foreground group-hover:text-foreground"><Icon name={item.icon} size={14} /></span>
        <span className="grid min-w-0 flex-1"><span className="text-[13px] font-medium">{item.label}</span>
          <span className="truncate text-xs text-muted-foreground">{item.detail}</span></span>
        <Icon name="chevron" size={14} className="text-muted-foreground opacity-0 transition-opacity group-hover:opacity-100" />
      </a>
    </li>)}</ul>
  </Card>
}

export default function DashboardPage({ navigate, project }: { navigate: Navigate; project: { id: string; name: string } }) {
  const { user } = useAuth()
  const { can } = usePermissions()
  const canBrowse = can('CATALOG_VIEW')
  const canViewActivity = can('ACTIVITY_VIEW')
  const canViewStorage = can('STORAGE_VIEW')
  const canManageStorage = can('STORAGE_MANAGE')
  const hour = new Date().getHours()
  const greeting = hour < 12 ? 'Good morning' : hour < 18 ? 'Good afternoon' : 'Good evening'
  const firstName = user?.name?.split(' ')[0]

  return <>
    <PageHeader eyebrow={<><Icon name="projects" size={13} /><span className="truncate">{project.name}</span></>}
      title={firstName ? `${greeting}, ${firstName}` : greeting}
      description={canBrowse ? canViewActivity ? 'Here’s what’s happening across your storage catalog, archives and recalls.'
        : 'Browse files and folders in your catalog.' : 'Welcome to Koonj.'}
      actions={<>
        {canViewActivity && <Button icon="activity" onClick={() => navigate('/activities')}>Activity</Button>}
        {canBrowse && <Button variant="primary" icon="folder" onClick={() => navigate('/explorer')}>Open catalog</Button>}
      </>} />
    {(canBrowse || canViewActivity) ? <Overview navigate={navigate} projectId={project.id} canBrowse={canBrowse} canViewActivity={canViewActivity}
      canViewStorage={canViewStorage} canManageStorage={canManageStorage} />
      : <Card><EmptyState icon="shield" title="Limited access">Your roles in this project don’t include the catalog or activity log. Ask a project administrator for access.</EmptyState></Card>}
  </>
}

function Overview({ navigate, projectId, canBrowse, canViewActivity, canViewStorage, canManageStorage }: {
  navigate: Navigate; projectId: string; canBrowse: boolean; canViewActivity: boolean; canViewStorage: boolean; canManageStorage: boolean
}) {
  const connections = useCatalogLocations(canBrowse)
  const jobs = useTransferJobs(canViewActivity)
  const catalog = useCatalogSnapshot(undefined, canBrowse)
  const { favorites } = useCatalogFavorites()
  const tokens = useQuery({ queryKey: ['account', projectId, 'tokens'], queryFn: ({ signal }) => mcpService.tokens(signal), meta: { inlineError: true } })
  const summary = dashboardSummary(catalog.data ?? [], jobs.data ?? [])
  const nameOf = (id: string | null) => (canBrowse ? connections.data?.find(item => item.id === id)?.name : undefined) ?? id ?? '—'

  const queries = [...(canBrowse ? [catalog, connections] : []), ...(canViewActivity ? [jobs] : [])]
  const failed = queries.find(query => query.isError)
  if (failed?.error) return <ApiPageState loadingLabel="Loading overview" error={failed.error}
    retry={() => { for (const query of queries) if (query.isError) void query.refetch() }}
    retrying={queries.some(query => query.isError && query.isFetching)} />
  if (queries.some(query => query.isPending)) return <ApiPageState loadingLabel="Loading overview" />

  const completed = (operation: TransferJobDTO['operation']) => jobs.data?.some(job => job.operation === operation && job.status === 'COMPLETED')
  const steps: Step[] = [
    ...(canBrowse ? [{ id: 'connect', title: 'Connect storage', detail: 'Register a local, NAS or S3-compatible location.',
      done: !!connections.data?.length, href: canManageStorage ? '/management' : undefined, action: 'Add' }] : []),
    ...(canBrowse ? [{ id: 'scan', title: 'Scan a source', detail: 'Catalog files and folders so you can search and archive them.',
      done: summary.totalCatalogedFiles > 0 || !!completed('SCAN'), href: '/explorer', action: 'Scan' }] : []),
    ...(canBrowse && favorites.data ? [{ id: 'pin', title: 'Pin a folder', detail: 'Star a folder or file in the Catalog to keep it one click away.',
      done: favorites.data.length > 0, href: '/explorer', action: 'Browse' }] : []),
    ...(canViewActivity ? [{ id: 'archive', title: 'Archive cold data', detail: 'Move files you rarely open to object storage and reclaim local space.',
      done: !!completed('ARCHIVE'), href: canBrowse ? '/explorer' : undefined, action: 'Start' }] : []),
    ...(tokens.data ? [{ id: 'mcp', title: 'Connect an AI assistant', detail: 'Use the MCP endpoint to query this catalog from Claude, Cursor or Windsurf.',
      done: tokens.data.length > 0, href: '/integration?section=mcp', action: 'Set up' }] : []),
  ]
  const shortcuts = [
    ...(canBrowse ? [{ href: '/explorer', label: 'Catalog', detail: 'Browse, search and archive files', icon: 'folder' as const }] : []),
    ...(canViewStorage ? [{ href: '/storage', label: 'Storage status', detail: 'Capacity, usage and savings', icon: 'drive' as const }] : []),
    ...(canManageStorage ? [{ href: '/management', label: 'Connections', detail: 'Add and test storage locations', icon: 'server' as const }] : []),
    { href: '/integration?section=mcp', label: 'AI assistant', detail: 'Connect an MCP client', icon: 'bot' as const },
    { href: '/projects', label: 'Project members', detail: 'Invite people to this project', icon: 'users' as const },
  ]

  return <>
    <StatStrip label="Project summary" items={[
      ...(canBrowse ? [
        { id: 'files', label: 'Cataloged files', value: count(summary.totalCatalogedFiles), icon: 'files' as const, tone: 'neutral', hint: `across ${count(connections.data?.length ?? 0)} locations` },
        { id: 'archived', label: 'In object storage', value: bytes(summary.s3ArchivedBytes), icon: 'cloud' as const, tone: 'blue', hint: 'archived from sources' },
        { id: 'reclaimed', label: 'Reclaimed locally', value: bytes(summary.reclaimedLocalBytes), icon: 'drive' as const, tone: 'green', hint: 'freed by purge archives' },
      ] : []),
      ...(canViewActivity ? [{ id: 'active', label: 'Active transfers', value: count(summary.activeTransferCount), icon: 'activity' as const, tone: 'yellow',
        hint: summary.activeTransferCount ? <span className="inline-flex items-center gap-1.5"><StatusDot tone="blue" pulse />running now</span> : 'all idle' }] : []),
    ]} />
    <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(300px,360px)]">
      <div className="grid min-w-0 gap-6">
        {canBrowse && <StaleDataCard navigate={navigate} />}
        {canViewActivity && <ActivityFeed jobs={jobs.data ?? []} nameOf={nameOf} navigate={navigate} />}
        {canBrowse && <QuickAccess navigate={navigate} />}
      </div>
      <aside className="grid min-w-0 gap-6" aria-label="Project overview">
        <GettingStarted steps={steps} navigate={navigate} storageKey={'koonj-getting-started-' + projectId} />
        {canViewStorage && <StorageLocations navigate={navigate} />}
        <Shortcuts navigate={navigate} items={shortcuts} />
      </aside>
    </div>
  </>
}
