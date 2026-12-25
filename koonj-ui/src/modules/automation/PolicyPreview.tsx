import { usePolicyPreview } from '../../api/hooks/queries'
import type { PolicyDefinition } from '../../api/types'
import { errorDetail } from '../../shared/notifications/activity'
import { LoadingRows } from '../../shared/ui/feedback'
import { Button, bytes } from '../../shared/ui/primitives'
import { files, previewNotes } from './policy'
import { zonedTime } from './schedule'

/** A dry run: the files a policy matches now and when it runs next. */
export function PolicyPreview({ policy, preview }: {
  policy: { definition: PolicyDefinition; zone: string }; preview: ReturnType<typeof usePolicyPreview>
}) {
  if (preview.isError) return <div role="alert" className="flex items-center justify-between gap-3 text-[13px] text-error">
    <span className="whitespace-pre-line">{errorDetail(preview.error) ?? 'The files could not be counted.'}</span>
    <Button size="sm" icon="retry" onClick={() => void preview.refetch()}>Retry</Button></div>
  if (!preview.data) return <LoadingRows label="Counting files" />
  const { matching, samples, nextRuns } = preview.data
  return <section className="transfer-selection" aria-label="Preview" aria-live="polite">
    <div className="transfer-selection-heading">
      <h3>{matching.fileCount ? `${bytes(matching.sizeBytes)} in ${files(matching.fileCount)} would ${policy.definition.operation === 'RECALL' ? 'be recalled' : 'be archived'}`
        : 'No files match now'}</h3>
      <p>Nothing has been transferred.</p>
    </div>
    {samples.length > 0 && <ul className="transfer-selection-list" aria-label="Largest files">{samples.map(sample =>
      <li key={sample.path}><span>{sample.path}</span><small>{bytes(sample.sizeBytes)}</small></li>)}</ul>}
    <div className="transfer-selection-note grid gap-1.5">
      {previewNotes(policy.definition, preview.data).map(note => <p key={note}>{note}</p>)}
      <p>Next scheduled times: {nextRuns.slice(0, 3).map(next => zonedTime(next, policy.zone)).join(' · ')}</p>
    </div>
  </section>
}
