import { useState } from 'react'
import { createColumnHelper, tableFeatures, useTable } from '@tanstack/react-table'
import { useDeletePolicy, useEnablePolicy, useRunPolicy } from '../../api/hooks/mutations'
import { useCatalogLocations, usePolicies, usePolicyPreview, usePolicyRuns } from '../../api/hooks/queries'
import { isActiveRun, policyRunLabels } from '../../api/mappers'
import type { PolicyDTO, PolicyRunDTO } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { DataTable } from '../../components/ui/data-table'
import { DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuSeparator, DropdownMenuTrigger } from '../../components/ui/dropdown-menu'
import { Tooltip } from '../../components/ui/tooltip'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Dialog, LoadingRows, type Navigate } from '../../shared/ui/feedback'
import { EmptyState, PageHeader, StatStrip, StatusDot, linkHandler } from '../../shared/ui/layout'
import { Badge, Button, Icon, bytes, count, date, duration, relativeTime, time } from '../../shared/ui/primitives'
import { actionLabel, describeRule, files, isPurge, runTone } from './policy'
import { PolicyEditor } from './PolicyEditor'
import { PolicyPreview } from './PolicyPreview'
import { RunDetails } from './RunDetails'
import { describeSchedule, zonedTime } from './schedule'

const pageSize = 25
const features = tableFeatures({})
const policyColumn = createColumnHelper<typeof features, PolicyDTO>()
const runColumn = createColumnHelper<typeof features, PolicyRunDTO>()
const failed = (run: PolicyRunDTO | null) => !!run && ['FAILED', 'PARTIAL_FAILURE'].includes(run.state)

const href = (params: Record<string, string | undefined>) => {
  const query = new URLSearchParams(Object.entries(params).filter((entry): entry is [string, string] => !!entry[1])).toString()
  return '/automation' + (query && '?' + query)
}

function Ago({ timestamp }: { timestamp: string }) {
  return <Tooltip content={`${date(timestamp)} · ${time(timestamp)}`} side="top"><time dateTime={timestamp} className="whitespace-nowrap">{relativeTime(timestamp)}</time></Tooltip>
}

/** Shows what a manual run would take before it starts. */
function RunNowDialog({ policy, onClose, onStarted }: { policy: PolicyDTO; onClose: () => void; onStarted: (run: PolicyRunDTO) => void }) {
  const [settings] = useState({ definition: policy.definition, cron: policy.cron, zone: policy.zone })
  const preview = usePolicyPreview(settings)
  const run = useRunPolicy()
  return <Dialog title={`Run ${policy.name} now?`} className="centered-form-dialog" onClose={() => { if (!run.isPending) onClose() }}>
    <div className="dialog-body"><PolicyPreview policy={policy} preview={preview} /></div>
    <div className="dialog-footer"><Button onClick={onClose} disabled={run.isPending}>Cancel</Button>
      <Button variant="primary" icon="play" disabled={run.isPending || (isPurge(policy.definition) && !preview.isSuccess)}
        onClick={() => run.mutate(policy.id, { onSuccess: onStarted })}>{run.isPending ? 'Starting…' : 'Run now'}</Button></div>
  </Dialog>
}

function DeleteDialog({ policy, onClose }: { policy: PolicyDTO; onClose: () => void }) {
  const remove = useDeletePolicy()
  return <Dialog title={`Delete ${policy.name}?`} className="centered-form-dialog" onClose={() => { if (!remove.isPending) onClose() }}>
    <div className="dialog-body"><p>The policy and its run history are deleted. Files stay where they are, and its jobs stay in the activity log.</p></div>
    <div className="dialog-footer"><Button onClick={onClose} disabled={remove.isPending}>Cancel</Button>
      <Button variant="danger" icon="trash" disabled={remove.isPending} onClick={() => remove.mutate(policy.id, { onSuccess: onClose })}>Delete policy</Button></div>
  </Dialog>
}

type Open = { dialog: 'edit' | 'enable' | 'run' | 'delete'; policy: PolicyDTO } | { dialog: 'new' }

function PolicyTable({ policies, nameOf, navigate, open }: {
  policies: PolicyDTO[]; nameOf: (id: string) => string; navigate: Navigate; open: (dialog: Open) => void
}) {
  const { can } = usePermissions()
  const enable = useEnablePolicy()
  const manage = can('POLICY_MANAGE')
  const canStart = (policy: PolicyDTO) => manage && can('CATALOG_VIEW') && can('TRANSFER_RUN') && (!isPurge(policy.definition) || can('TRANSFER_PURGE'))
  const table = useTable({ features, data: policies, getRowId: policy => policy.id, columns: policyColumn.columns([
    policyColumn.display({ id: 'policy', header: 'Policy', cell: ({ row: { original: policy } }) => <div className="grid min-w-0 gap-0.5">
      <strong className="truncate font-medium" title={policy.name}>{policy.name}</strong>
      <span className="text-xs text-muted-foreground">{describeRule(policy.definition)}</span></div> }),
    policyColumn.display({ id: 'action', header: 'Action', cell: ({ row: { original: { definition } } }) => <div className="grid min-w-0 gap-0.5 text-[13px]">
      <span>{actionLabel(definition)}</span>
      <span className="flex min-w-0 flex-wrap items-center gap-1 text-xs text-muted-foreground">{nameOf(definition.sourceConnectionId)}
        <Icon name="arrow" size={12} /><span className="sr-only"> to </span>{nameOf(definition.targetConnectionId)}</span></div> }),
    policyColumn.display({ id: 'schedule', header: 'Schedule', cell: ({ row: { original: policy } }) => <div className="grid gap-0.5 text-[13px]">
      <span>{describeSchedule(policy.cron)}</span>
      <span className="text-xs text-muted-foreground">{policy.nextRunAt ? `Next ${zonedTime(policy.nextRunAt, policy.zone)}` : policy.zone}</span></div> }),
    policyColumn.display({ id: 'last', header: 'Last run', cell: ({ row: { original: { lastRun } } }) => {
      if (!lastRun) return <span className="text-muted-foreground">Not run yet</span>
      const target = href({ tab: 'runs', run: lastRun.id })
      return <div className="grid justify-items-start gap-1"><a href={target} onClick={linkHandler(target, navigate)} aria-label={`Last run: ${policyRunLabels[lastRun.state]}`}>
        <Badge tone={runTone[lastRun.state]} dot>{policyRunLabels[lastRun.state]}</Badge></a>
        <small className="text-xs text-muted-foreground"><Ago timestamp={lastRun.createdAt} /></small></div>
    } }),
    policyColumn.display({ id: 'state', header: 'State', cell: ({ row: { original: policy } }) =>
      <Badge tone={policy.enabled ? 'green' : 'neutral'}>{policy.enabled ? 'On' : 'Off'}</Badge> }),
    policyColumn.display({ id: 'actions', header: 'Actions', meta: { srOnlyHeader: true, className: 'text-right' }, cell: ({ row: { original: policy } }) => <DropdownMenu>
      <DropdownMenuTrigger asChild><Button size="icon" variant="quiet" icon="more" aria-label={`Actions for ${policy.name}`} /></DropdownMenuTrigger>
      <DropdownMenuContent align="end" className="w-52">
        {canStart(policy) && <>
          <DropdownMenuItem disabled={isActiveRun(policy.lastRun)} onSelect={() => open({ dialog: 'run', policy })}><Icon name="play" size={14} />Run now</DropdownMenuItem>
          <DropdownMenuItem onSelect={() => open({ dialog: 'edit', policy })}><Icon name="edit" size={14} />Edit</DropdownMenuItem></>}
        {policy.enabled ? manage && <DropdownMenuItem disabled={enable.isPending} onSelect={() => enable.mutate({ id: policy.id, enabled: false })}>
          <Icon name="pause" size={14} />Turn off</DropdownMenuItem>
          : canStart(policy) && <DropdownMenuItem disabled={enable.isPending} onSelect={() => isPurge(policy.definition)
            ? open({ dialog: 'enable', policy }) : enable.mutate({ id: policy.id, enabled: true })}><Icon name="check" size={14} />Turn on</DropdownMenuItem>}
        <DropdownMenuItem onSelect={() => navigate(href({ tab: 'runs', policy: policy.id }))}><Icon name="activity" size={14} />Run history</DropdownMenuItem>
        {manage && <><DropdownMenuSeparator />
          <DropdownMenuItem disabled={isActiveRun(policy.lastRun)} onSelect={() => open({ dialog: 'delete', policy })}><Icon name="trash" size={14} />Delete</DropdownMenuItem></>}
      </DropdownMenuContent></DropdownMenu> }),
  ]) })
  return <div className="activity-viewport" role="region" aria-label="Scrollable policy table" tabIndex={0}>
    <DataTable table={table} className="activity-table min-w-[900px]" colgroup={<colgroup><col className="w-[28%]" /><col className="w-[21%]" /><col className="w-[23%]" />
      <col className="w-[150px]" /><col className="w-[70px]" /><col className="w-[52px]" /></colgroup>} /></div>
}

function RunTable({ policies, policyId, nameOf, navigate }: {
  policies: PolicyDTO[]; policyId?: string; nameOf: (id: string) => string; navigate: Navigate
}) {
  const [page, setPage] = useState(0)
  const runs = usePolicyRuns({ policyId, page, size: pageSize })
  const table = useTable({ features, data: runs.data?.content ?? [], getRowId: run => run.id, columns: runColumn.columns([
    runColumn.display({ id: 'policy', header: 'Policy', cell: ({ row: { original: run } }) => <div className="grid min-w-0 gap-0.5">
      <strong className="truncate font-medium" title={run.policyName}>{run.policyName}</strong>
      <span className="text-xs text-muted-foreground">{actionLabel(run.definition)} · {nameOf(run.definition.sourceConnectionId)} to {nameOf(run.definition.targetConnectionId)}</span></div> }),
    runColumn.display({ id: 'result', header: 'Result', cell: ({ row: { original: run } }) => <div className="grid justify-items-start gap-1">
      <Badge tone={runTone[run.state]} dot>{policyRunLabels[run.state]}</Badge>
      {run.reason && <small className="text-xs text-muted-foreground">{run.reason}</small>}</div> }),
    runColumn.display({ id: 'files', header: 'Transferred', cell: ({ row: { original: run } }) => <div className="grid gap-0.5 text-[13px]">
      <span>{files(run.succeededFiles)} · {bytes(run.transferredBytes)}</span>
      {run.failedFiles > 0 && <small className="text-xs text-error">{count(run.failedFiles)} failed</small>}</div> }),
    runColumn.display({ id: 'started', header: 'Started', cell: ({ row: { original: run } }) => <div className="grid gap-0.5 text-[13px]">
      <Ago timestamp={run.createdAt} />
      <small className="text-xs text-muted-foreground">{run.trigger === 'SCHEDULE' ? 'Schedule' : run.triggeredBy ?? 'Manual'}
        {run.completedAt && run.state !== 'SKIPPED' && ` · ${duration(Math.max(0, Math.round((Date.parse(run.completedAt) - Date.parse(run.createdAt)) / 1000)))}`}</small></div> }),
    runColumn.display({ id: 'details', header: 'Details', meta: { srOnlyHeader: true, className: 'text-right' }, cell: ({ row: { original: run } }) =>
      <Button size="sm" aria-label={`Details of the ${run.policyName} run from ${date(run.createdAt)}, ${time(run.createdAt)}`}
        onClick={() => navigate(href({ tab: 'runs', policy: policyId, run: run.id }), { keepScroll: true })}>Details</Button> }),
  ]) })
  if (runs.isError && !runs.data) return <div className="flex items-center justify-between gap-3 p-4 text-[13px] text-error"><span>Policy runs could not be loaded.</span>
    <Button size="sm" icon="retry" onClick={() => void runs.refetch()}>Retry</Button></div>
  if (!runs.data) return <LoadingRows label="Loading policy runs" />
  return <>
    <div className="flex flex-wrap items-center gap-2 border-b border-border px-4 py-3">
      <label className="flex items-center gap-2 text-[13px]">Policy<select value={policyId ?? ''} onChange={event => {
        setPage(0)
        navigate(href({ tab: 'runs', policy: event.target.value }), { keepScroll: true })
      }}><option value="">All policies</option>{policies.map(policy => <option key={policy.id} value={policy.id}>{policy.name}</option>)}</select></label>
      <span className="ml-auto text-xs text-muted-foreground tabular-nums">{count(runs.data.totalElements)} {runs.data.totalElements === 1 ? 'run' : 'runs'}</span>
    </div>
    {runs.data.content.length ? <div className="activity-viewport" role="region" aria-label="Scrollable run table" tabIndex={0}>
      <DataTable table={table} className="activity-table min-w-[820px]" colgroup={<colgroup><col className="w-[30%]" /><col className="w-[30%]" /><col className="w-[18%]" />
        <col className="w-[150px]" /><col className="w-[90px]" /></colgroup>} /></div>
      : <EmptyState icon="activity" title="No runs yet">Runs appear here when a policy starts on schedule or by hand.</EmptyState>}
    {runs.data.totalPages > 1 && <div className="catalog-pagination"><span>Page {page + 1} of {runs.data.totalPages}</span>
      <div className="catalog-page-actions"><Button size="sm" disabled={page === 0} onClick={() => setPage(page - 1)}>Previous</Button>
        <Button size="sm" disabled={page + 1 >= runs.data.totalPages} onClick={() => setPage(page + 1)}>Next</Button></div></div>}
  </>
}

export default function AutomationPage({ query, navigate }: { query: string; navigate: Navigate }) {
  const { can } = usePermissions()
  const params = new URLSearchParams(query)
  const tab = params.get('tab') === 'runs' ? 'runs' : 'policies'
  const policyId = params.get('policy') ?? undefined
  const runId = params.get('run')
  const policies = usePolicies()
  const canBrowse = can('CATALOG_VIEW')
  const locations = useCatalogLocations(canBrowse)
  const [open, setOpen] = useState<Open>()
  const canCreate = canBrowse && can('POLICY_MANAGE') && can('TRANSFER_RUN')
  const nameOf = (id: string) => locations.data?.find(location => location.id === id)?.name
    ?? (canBrowse && locations.isPending ? 'Loading…' : `Storage ${id.slice(0, 8)}`)

  if (!policies.data) return <ApiPageState loadingLabel="Loading automation" error={policies.error ?? undefined}
    retry={() => void policies.refetch()} retrying={policies.isFetching} />
  const all = policies.data
  const running = all.filter(policy => isActiveRun(policy.lastRun)).length
  const next = all.filter(policy => policy.nextRunAt).sort((a, b) => Date.parse(a.nextRunAt!) - Date.parse(b.nextRunAt!))[0]
  const create = canCreate && <Button variant="primary" icon="plus" disabled={!locations.data} onClick={() => setOpen({ dialog: 'new' })}>New policy</Button>
  const close = () => setOpen(undefined)

  return <>
    <PageHeader title="Automation" description="Archive and recall files on a schedule, by rules you set."
      eyebrow={<><StatusDot tone={running ? 'blue' : 'green'} pulse={running > 0} />{running ? `${count(running)} running · updating live` : 'No policy is running'}</>}
      actions={create} />
    <StatStrip label="Automation summary" items={[
      { id: 'on', label: 'Turned on', value: count(all.filter(policy => policy.enabled).length), hint: `of ${count(all.length)}`, icon: 'clock' },
      { id: 'running', label: 'Running', value: count(running), icon: 'retry', tone: 'blue' },
      { id: 'next', label: 'Next run', value: next ? relativeTime(next.nextRunAt!) : '—', hint: next?.name, icon: 'play', tone: 'green' },
      { id: 'failed', label: 'Last run failed', value: count(all.filter(policy => failed(policy.lastRun)).length), icon: 'warning', tone: 'red' },
    ]} />
    <section className="panel activity-panel" aria-label={tab === 'runs' ? 'Run history' : 'Policies'}>
      <div className="inspector-tabs" role="group" aria-label="Automation views">{([['policies', 'Policies'], ['runs', 'Run history']] as const).map(([id, label]) =>
        <button key={id} type="button" aria-pressed={tab === id} onClick={() => navigate(href({ tab: id === 'runs' ? id : undefined }), { keepScroll: true })}
          className="text-[13px] font-medium text-muted-foreground aria-pressed:text-foreground aria-pressed:shadow-[inset_0_-2px_0_var(--ink)]">{label}</button>)}</div>
      {tab === 'runs' ? <RunTable key={policyId} policies={all} policyId={policyId} nameOf={nameOf} navigate={navigate} />
        : all.length ? <PolicyTable policies={all} nameOf={nameOf} navigate={navigate} open={setOpen} />
        : <EmptyState icon="clock" title="No policies yet" action={create}>{canCreate
          ? 'Create one to archive unused files every night, or to recall a folder before it is needed.' : 'An administrator can create policies that archive or recall files on a schedule.'}</EmptyState>}
    </section>
    {open?.dialog === 'new' && <PolicyEditor locations={locations.data ?? []} onClose={close} />}
    {(open?.dialog === 'edit' || open?.dialog === 'enable') && <PolicyEditor policy={open.policy} enable={open.dialog === 'enable' || undefined}
      locations={locations.data ?? []} onClose={close} />}
    {open?.dialog === 'run' && <RunNowDialog policy={open.policy} onClose={close} onStarted={run => { close(); navigate(href({ tab: 'runs', run: run.id })) }} />}
    {open?.dialog === 'delete' && <DeleteDialog policy={open.policy} onClose={close} />}
    {runId && <RunDetails key={runId} id={runId} nameOf={nameOf} navigate={navigate}
      onClose={() => navigate(href({ tab: 'runs', policy: policyId }), { keepScroll: true })} />}
  </>
}
