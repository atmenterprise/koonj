import { useState } from 'react'
import { createColumnHelper, tableFeatures, useTable } from '@tanstack/react-table'
import { DataTable } from '../../components/ui/data-table'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { jobHistoryKey, queryKeys, useCatalogLocations, useTransferJobs } from '../../api/hooks/queries'
import { isActiveJob, jobLabels, operationLabels } from '../../api/mappers'
import type { JobAction, TransferJobDTO } from '../../api/types'
import { transferService } from '../../api/services/transferService'
import { useAuth } from '../../auth/AuthProvider'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { useActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { errorDetail } from '../../shared/notifications/activity'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { JobStatusBadge } from '../../shared/ui/feedback'
import { Button, Icon, count, percent } from '../../shared/ui/primitives'
import { JobDetails, JobTime } from './JobDetails'

const pageSize = 25
const features = tableFeatures({})
const column = createColumnHelper<typeof features, TransferJobDTO>()
const filters = ['All activity', 'Active', 'Completed', 'Needs attention'] as const
const operationIcons = { ARCHIVE: 'upload', RECALL: 'download', SCAN: 'scan' } as const
const needsAttention = (job: TransferJobDTO) => job.status === 'FAILED' || job.status === 'PARTIAL_FAILURE'
const controls = {
  PAUSE: { label: 'Pause', icon: 'pause' },
  RESUME: { label: 'Resume', icon: 'play' },
  STOP: { label: 'Stop', icon: 'stop' },
  RESTART: { label: 'Restart', icon: 'retry' },
} as const

function actionsFor(job: TransferJobDTO, can: ReturnType<typeof usePermissions>['can']): JobAction[] {
  if (!job.controllable || !can('ACTIVITY_CONTROL')) return []
  const canRun = job.operation === 'SCAN' ? can('CATALOG_OPERATE') || can('STORAGE_MANAGE')
    : can('TRANSFER_RUN') && (job.operation !== 'ARCHIVE' || job.archiveMode !== 'PURGE' || can('TRANSFER_PURGE'))
  if (job.status === 'RUNNING' || job.status === 'PENDING') return ['PAUSE', 'STOP']
  if (job.status === 'PAUSING') return ['STOP']
  if (job.status === 'PAUSED') return canRun ? ['RESUME', 'STOP'] : ['STOP']
  if (job.status === 'STOPPED' && !job.restartedAs && canRun) return ['RESTART']
  return []
}

function JobProgress({ job }: { job: TransferJobDTO }) {
  const running = ['RUNNING', 'PAUSING', 'STOPPING'].includes(job.status)
  const indeterminate = running && !job.totalFiles
  const value = job.status === 'COMPLETED' ? 100 : percent(job.processedFiles, job.totalFiles)
  const unit = job.operation === 'SCAN' ? (job.totalFiles === 1 ? 'entry' : 'entries') : (job.totalFiles === 1 ? 'file' : 'files')
  return <div className="activity-progress" data-status={job.status}>
    <div className="activity-progress-caption">
      {running && <span className="activity-progress-spinner"><Icon name="retry" size={13} /></span>}
      <span>{job.status === 'PENDING' ? 'Queued' : indeterminate ? 'Preparing…' : `${count(job.processedFiles)} / ${count(job.totalFiles)} ${unit}`}</span>
    </div>
    <div className={`activity-progress-meter${indeterminate ? ' indeterminate' : ''}`}
      role="progressbar" aria-label={`Progress of job ${job.id}`} aria-valuenow={indeterminate ? undefined : value}
      aria-valuetext={indeterminate ? 'Preparing' : undefined}>
      <span style={indeterminate ? undefined : { width: `${value}%` }} />
    </div>
  </div>
}

export default function AuditLogPage({ initialJob }: { initialJob: string | null }) {
  const { user } = useAuth()
  const { can } = usePermissions()
  const canBrowse = can('CATALOG_VIEW')
  const { notify } = useActivityNotifications()
  const client = useQueryClient()
  const jobs = useTransferJobs(true, true)
  const connections = useCatalogLocations(canBrowse)
  const [filter, setFilter] = useState<typeof filters[number]>('All activity')
  const [search, setSearch] = useState('')
  const [page, setPage] = useState<number>()
  const [expanded, setExpanded] = useState(initialJob)
  const control = useMutation({
    mutationFn: ({ id, action }: { id: string; action: JobAction }) => transferService.controlJob(id, action),
    onSuccess: (updated, { id, action }) => {
      client.setQueryData<TransferJobDTO[]>(jobHistoryKey, previous => action === 'RESTART'
        ? [updated, ...(previous ?? []).filter(job => job.id !== updated.id)
          .map(job => job.id === id ? { ...job, restartedAs: updated.id } : job)]
        : (previous ?? []).map(job => job.id === id ? updated : job))
      if (action === 'RESTART') {
        setFilter('All activity')
        setSearch('')
        setPage(0)
        setExpanded(updated.id)
      }
      void client.invalidateQueries({ queryKey: queryKeys.jobs })
      void client.invalidateQueries({ queryKey: queryKeys.activeArchives })
      if (updated.status === 'PAUSED' || updated.status === 'STOPPED') void client.invalidateQueries({ queryKey: queryKeys.files })
    },
    onError: (error, { action }) => {
      notify({ tone: 'error', title: `Could not ${controls[action].label.toLowerCase()} job`, detail: errorDetail(error) })
      void client.invalidateQueries({ queryKey: queryKeys.jobs })
    },
  })
  const nameOf = (id: string | null) => {
    if (!id) return '—'
    if (!canBrowse) return id
    return connections.data?.find(item => item.id === id)?.name
      ?? (connections.isPending ? 'Loading connection…' : 'Unknown connection')
  }
  const actorOf = (job: TransferJobDTO) => {
    if (job.triggeredByName) return job.triggeredByName
    const account = job.triggeredBy
    if (user && account && (account === user.id || account.toLowerCase() === user.email?.toLowerCase())) return user.name
    return account ?? 'Not recorded'
  }
  const query = search.trim().toLowerCase()
  const filtered = (jobs.data ?? []).filter(job => {
    const matches = filter === 'All activity' || (filter === 'Active' && (isActiveJob(job) || job.status === 'PAUSED'))
      || (filter === 'Completed' && job.status === 'COMPLETED')
      || (filter === 'Needs attention' && needsAttention(job))
    return matches && [job.id, operationLabels[job.operation], jobLabels[job.status], nameOf(job.sourceConnectionId),
      nameOf(job.targetConnectionId), actorOf(job), job.triggeredBy ?? '', ...job.requestedPaths].join(' ').toLowerCase().includes(query)
  })
  const pageCount = Math.max(1, Math.ceil(filtered.length / pageSize))
  const selectedPage = Math.min(pageCount - 1, page ?? Math.max(0, Math.floor(filtered.findIndex(job => job.id === initialJob) / pageSize)))
  const visible = filtered.slice(selectedPage * pageSize, (selectedPage + 1) * pageSize)

  const columns = column.columns([
    column.display({ id: 'details', header: 'Details', meta: { srOnlyHeader: true }, cell: ({ row: { original: job } }) => {
      const open = expanded === job.id
      return <Button className="icon-button activity-disclosure" variant="quiet" icon={open ? 'down' : 'chevron'}
        aria-label={`Details for ${operationLabels[job.operation].toLowerCase()} job ${job.id}`}
        aria-expanded={open} aria-controls={open ? 'job-details-' + job.id : undefined} onClick={() => setExpanded(open ? null : job.id)} />
    } }),
    column.display({ id: 'activity', header: 'Activity', cell: ({ row: { original: job } }) => <div className="activity-operation">
      <span className={`icon-tile ${job.operation === 'RECALL' ? 'blue' : job.operation === 'ARCHIVE' ? 'yellow' : 'neutral'}`}>
        <Icon name={operationIcons[job.operation]} size={15} />
      </span>
      <span><strong>{operationLabels[job.operation]}</strong><small><code title={job.id}>{job.id.slice(0, 8)}</code></small></span>
    </div> }),
    column.display({ id: 'storage', header: 'Storage locations', cell: ({ row: { original: job } }) => {
      const destination = job.targetConnectionId ? nameOf(job.targetConnectionId) : undefined
      return <div className="activity-storage">
        <span>{nameOf(job.sourceConnectionId)}</span>
        {destination && <><span className="activity-storage-arrow" aria-hidden="true">→</span>
          <span className="sr-only"> to </span><span>{destination}</span></>}
      </div>
    } }),
    column.display({ id: 'actor', header: 'Triggered by', cell: ({ row: { original: job } }) => <span className="activity-actor">{actorOf(job)}</span> }),
    column.display({ id: 'started', header: 'Started', cell: ({ row: { original: job } }) =>
      <JobTime timestamp={job.startedAt} fallback={job.status === 'PENDING' ? 'Queued' : 'Not recorded'} /> }),
    column.display({ id: 'finished', header: 'Finished', cell: ({ row: { original: job } }) => <JobTime timestamp={job.completedAt} /> }),
    column.display({ id: 'progress', header: 'Progress', cell: ({ row: { original: job } }) => <JobProgress job={job} /> }),
    column.display({ id: 'status', header: 'Status', cell: ({ row: { original: job } }) => <>
      <JobStatusBadge status={job.status} />
      {job.failedFiles > 0 && <small className="activity-failure-count">{count(job.failedFiles)} {job.failedFiles === 1 ? 'failure' : 'failures'}</small>}
      <div className="activity-job-controls">{actionsFor(job, can).map(action =>
        <Button key={action} variant="quiet" icon={controls[action].icon} disabled={control.isPending}
          aria-label={`${controls[action].label} ${operationLabels[job.operation].toLowerCase()} job ${job.id}`}
          title={action === 'PAUSE' || action === 'STOP' ? 'Takes effect at the next safe checkpoint' : undefined}
          onClick={() => control.mutate({ id: job.id, action })}>{controls[action].label}</Button>)}</div>
    </> }),
  ])
  const table = useTable({ features, columns, data: visible, getRowId: job => job.id })

  if (jobs.isError && !jobs.data) return <ApiPageState loadingLabel="Loading activity" error={jobs.error}
    retry={() => void jobs.refetch()} retrying={jobs.isFetching} />
  if (jobs.isPending) return <ApiPageState loadingLabel="Loading activity" />

  return <>
    <div className="page-heading"><div><h1>Activity log</h1><p>Track the archive, recall and scan jobs you started in this project.</p></div></div>
    <section className="panel activity-panel" aria-label="Job history">
      <div className="table-tools">
        <div className="filters" aria-label="Activity filters">{filters.map(value =>
          <button key={value} aria-pressed={value === filter} onClick={() => { setFilter(value); setPage(0) }}>{value}</button>)}</div>
        <label className="search"><Icon name="search" size={15} /><input type="search" aria-label="Search activity" placeholder="Search activity"
          value={search} onChange={event => { setSearch(event.target.value); setPage(0) }} /></label>
      </div>
      {visible.length > 0 ?
        <div className="activity-viewport" role="region" aria-label="Scrollable activity table" tabIndex={0}>
          <DataTable table={table} className="activity-table activity-ledger"
            colgroup={<colgroup><col className="activity-disclosure-column" /><col className="activity-name-column" />
              <col className="activity-storage-column" /><col className="activity-actor-column" />
              <col className="activity-time-column" /><col className="activity-time-column" />
              <col className="activity-progress-column" /><col className="activity-status-column" /></colgroup>}
            rowProps={row => ({ className: expanded === row.original.id ? 'expanded' : undefined })}
            renderAfterRow={row => expanded === row.original.id && <tr className="details-row">
              <td colSpan={8} className="details-cell"><JobDetails job={row.original} id={'job-details-' + row.original.id} actor={actorOf(row.original)} /></td>
            </tr>} />
        </div> : <div className="empty flex flex-col items-center gap-2">
          <span className="grid size-9 place-items-center rounded-full bg-subtle"><Icon name="activity" size={16} /></span>No matching jobs.
        </div>}
      <div className="catalog-pagination">
        <span aria-live="polite">{count(filtered.length)} {filtered.length === 1 ? 'activity' : 'activities'}</span>
        <div className="catalog-page-actions">
          <Button disabled={selectedPage === 0} onClick={() => setPage(selectedPage - 1)}>Previous</Button>
          <span>Page {selectedPage + 1} of {pageCount}</span>
          <Button disabled={selectedPage + 1 === pageCount} onClick={() => setPage(selectedPage + 1)}>Next</Button>
        </div>
      </div>
    </section>
  </>
}
