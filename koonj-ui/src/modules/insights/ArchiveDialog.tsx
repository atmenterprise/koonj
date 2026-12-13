import { useState, type FormEvent } from 'react'
import { useArchiveUnusedMutation } from '../../api/hooks/mutations'
import { useArchivePreview } from '../../api/hooks/queries'
import type { ArchiveMode, CatalogLocationDTO } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { Dialog, LoadingRows } from '../../shared/ui/feedback'
import { Button, bytes, count } from '../../shared/ui/primitives'
import { ArchiveOptions } from '../catalog/ArchiveOptions'
import { transferTargets } from '../catalog/transferSelection'
import { archiveNotes, fileParams, type InsightsView } from './insightsView'

const filesLabel = (value: number) => `${count(value)} ${value === 1 ? 'file' : 'files'}`

/** Archives a quick win, heatmap cell or every stale file. The server selects the files, so only the filter is sent. */
export function ArchiveDialog({ view, label, locations, onClose }: {
  view: InsightsView; label: string; locations: CatalogLocationDTO[]; onClose: () => void
}) {
  const { can } = usePermissions()
  const [mode, setMode] = useState<ArchiveMode>('COPY')
  const [chosenSource, setChosenSource] = useState<string>()
  const [chosenTarget, setChosenTarget] = useState<string>()
  const { connectionId, ...filter } = fileParams(view)
  const overview = useArchivePreview({ ...filter, connectionId })
  const sourceId = chosenSource ?? overview.data?.[0]?.connectionId
  const source = locations.find(location => location.id === sourceId)
  const targets = source ? transferTargets('archive', source, locations) : []
  const targetId = targets.some(target => target.id === chosenTarget) ? chosenTarget : targets.length === 1 ? targets[0].id : undefined
  // The destination may already hold some of these paths for another source.
  const detail = useArchivePreview({ ...filter, connectionId: sourceId, targetConnectionId: targetId }, !!sourceId)
  const preview = detail.data?.find(item => item.connectionId === sourceId)
  const archive = useArchiveUnusedMutation()
  const ready = !!preview?.batch.fileCount && !!targetId && !detail.isPlaceholderData
  const failed = overview.isError || detail.isError

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (!ready || !sourceId || !targetId) return
    const form = new FormData(event.currentTarget)
    archive.mutate({ ...filter, sourceConnectionId: sourceId, targetConnectionId: targetId,
      storageClass: String(form.get('storageClass')), archiveMode: mode }, { onSuccess: onClose })
  }

  return <Dialog title="Archive stale files" className="catalog-transfer-dialog centered-form-dialog" onClose={() => { if (!archive.isPending) onClose() }}>
    <form onSubmit={submit}>
      <div className="dialog-body">
        {failed ? <div className="flex items-center justify-between gap-3 text-[13px] text-error"><span>The files could not be counted.</span>
          <Button type="button" size="sm" icon="retry" onClick={() => { void overview.refetch(); if (sourceId) void detail.refetch() }}>Retry</Button></div>
          : !overview.data ? <LoadingRows label="Counting files" />
          : !overview.data.length ? <p>No files match any more. They may have been archived or used since this page loaded.</p>
          : <>
            {overview.data.length > 1 && <label>Source<select value={sourceId} disabled={archive.isPending}
              onChange={event => setChosenSource(event.target.value)}>
              {overview.data.map(item => <option key={item.connectionId} value={item.connectionId}>
                {item.name} · {bytes(item.matching.sizeBytes)} in {filesLabel(item.matching.fileCount)}</option>)}
            </select><small>Each job archives from one source.</small></label>}
            <section className="transfer-selection" aria-label="Files to archive" aria-busy={detail.isPlaceholderData}>
              <div className="transfer-selection-heading">
                <h3>{preview ? `${bytes(preview.batch.sizeBytes)} in ${filesLabel(preview.batch.fileCount)}` : 'Counting files…'}</h3>
                <p>{label} · {source?.name}</p>
              </div>
              {preview && <div className="transfer-selection-note grid gap-1.5" aria-live="polite">
                {archiveNotes(preview, mode).map(note => <p key={note}>{note}</p>)}</div>}
            </section>
            <label>Destination<select required value={targetId ?? ''} disabled={archive.isPending}
              onChange={event => setChosenTarget(event.target.value)}><option value="" disabled>Choose a destination</option>
              {targets.map(target => <option value={target.id} key={target.id}>{target.name}</option>)}</select></label>
            {source && !targets.length && <p>No active destination connections support this transfer.</p>}
            <ArchiveOptions mode={mode} canPurge={can('TRANSFER_PURGE')} onModeChange={setMode} />
          </>}
      </div>
      <div className="dialog-footer"><Button type="button" onClick={onClose} disabled={archive.isPending}>Cancel</Button>
        <Button type="submit" variant="primary" disabled={!ready || archive.isPending}>
          {archive.isPending ? 'Submitting…' : 'Submit archive'}</Button></div>
    </form>
  </Dialog>
}
