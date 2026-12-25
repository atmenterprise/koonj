import { useStopPolicyRun } from '../../api/hooks/mutations'
import { usePolicyRun } from '../../api/hooks/queries'
import { isActiveRun, operationLabels, policyRunLabels } from '../../api/mappers'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { Dialog, JobStatusBadge, LoadingRows, type Navigate } from '../../shared/ui/feedback'
import { linkHandler } from '../../shared/ui/layout'
import { Badge, Button, Progress, bytes, count, percent } from '../../shared/ui/primitives'
import { JobTime } from '../activity/JobDetails'
import { actionLabel, describeRule, files, runTone } from './policy'

export function RunDetails({ id, nameOf, navigate, onClose }: {
  id: string; nameOf: (id: string) => string; navigate: Navigate; onClose: () => void
}) {
  const { can } = usePermissions()
  const details = usePolicyRun(id)
  const stop = useStopPolicyRun()
  const run = details.data?.run
  const active = isActiveRun(run)
  const canStop = can('POLICY_MANAGE') || (can('ACTIVITY_VIEW') && can('ACTIVITY_CONTROL'))
  const done = run ? run.succeededFiles + run.failedFiles + run.skippedFiles : 0
  return <Dialog title={run ? run.policyName : 'Policy run'} className="centered-form-dialog" onClose={onClose}>
    <div className="dialog-body">
      {details.isError && !run ? <div className="flex items-center justify-between gap-3 text-[13px] text-error"><span>{details.error.message}</span>
        <Button size="sm" icon="retry" onClick={() => void details.refetch()}>Retry</Button></div>
        : !run ? <LoadingRows label="Loading policy run" />
        : <>
          <div className="flex flex-wrap items-center gap-2 text-[13px]"><Badge tone={runTone[run.state]} dot>{policyRunLabels[run.state]}</Badge>
            <span>{actionLabel(run.definition)} · {nameOf(run.definition.sourceConnectionId)} to {nameOf(run.definition.targetConnectionId)}</span></div>
          <p>{describeRule(run.definition)}</p>
          {run.reason && <p role="status" className="whitespace-pre-line">{run.reason}</p>}
          {run.matchedFiles !== null && run.matchedFiles > 0 && <div className="grid gap-1.5">
            <Progress value={percent(done, run.matchedFiles)} label="Files handled in finished jobs" />
            <small className="text-xs text-muted-foreground">{count(done)} of {files(run.matchedFiles)} ({bytes(run.matchedBytes ?? 0)}) handled in finished jobs</small></div>}
          <dl className="activity-job-facts">
            <div><dt>Started by</dt><dd>{run.trigger === 'SCHEDULE' ? 'Schedule' : run.triggeredBy ?? 'Not recorded'}</dd></div>
            <div><dt>Started</dt><dd><JobTime timestamp={run.createdAt} /></dd></div>
            <div><dt>Finished</dt><dd><JobTime timestamp={run.completedAt} /></dd></div>
            <div><dt>Succeeded</dt><dd>{count(run.succeededFiles)}</dd></div>
            <div><dt>Failed</dt><dd>{count(run.failedFiles)}</dd></div>
            <div><dt>Skipped</dt><dd>{count(run.skippedFiles)}</dd></div>
            <div><dt>Transferred</dt><dd>{bytes(run.transferredBytes)}</dd></div>
          </dl>
          {details.data!.jobs.length > 0 && <section className="activity-detail-section" aria-label="Jobs">
            <h3>Jobs</h3>
            <table className="activity-detail-table"><thead><tr><th scope="col">Job</th><th scope="col">Status</th><th scope="col">Files</th></tr></thead>
              <tbody>{details.data!.jobs.map(job => {
                const href = '/activities?' + new URLSearchParams({ job: job.id })
                return <tr key={job.id}>
                  <td>{can('ACTIVITY_VIEW') ? <a className="underline underline-offset-2" href={href} onClick={linkHandler(href, navigate)}>{operationLabels[job.operation]}</a>
                    : operationLabels[job.operation]} <code>{job.id.slice(0, 8)}</code></td>
                  <td><JobStatusBadge status={job.status} /></td>
                  <td>{count(job.processedFiles)} / {count(job.totalFiles)}{job.failedFiles > 0 && ` · ${count(job.failedFiles)} failed`}</td>
                </tr>
              })}</tbody></table>
          </section>}
        </>}
    </div>
    <div className="dialog-footer">
      {active && canStop && <Button variant="danger" icon="stop" disabled={stop.isPending} onClick={() => stop.mutate(id)}>Stop run</Button>}
      <Button onClick={onClose}>Close</Button></div>
  </Dialog>
}
