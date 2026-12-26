import { useState, type FormEvent } from 'react'
import { useSaveTransferLimits } from '../../api/hooks/mutations'
import type { StorageConnectionDTO, TransferLimitsDTO, TransferWindowDTO } from '../../api/types'
import { Dialog } from '../../shared/ui/feedback'
import { Button } from '../../shared/ui/primitives'
import { localZone, timeZones, weekdays } from '../automation/schedule'
import { businessHours, cleaned, dayNames, dayOf, editable, maxWindows, megabyte } from './transferWindows'

const wholeNumber = (value: string) => value === '' ? null : Number(value)

function WindowFields({ window, label, onChange, onRemove }: {
  window: TransferWindowDTO; label: string; onChange: (changes: Partial<TransferWindowDTO>) => void; onRemove: () => void
}) {
  const overnight = window.start && window.end && window.end <= window.start
  return <fieldset className="grid min-w-0 gap-3 rounded-lg border border-border p-3">
    <legend className="sr-only">{label}</legend>
    <div className="flex items-center justify-between gap-2"><strong className="text-[13px] font-semibold">{label}</strong>
      <Button size="sm" variant="quiet" aria-label={`Remove ${label.toLowerCase()}`} onClick={onRemove}>Remove</Button></div>
    <div role="group" aria-label={`Days of ${label.toLowerCase()}`} className="flex flex-wrap gap-x-4">
      {dayNames.map(day => <label key={day} className="check-label"><input type="checkbox" aria-label={weekdays[day]} required={!window.days.length}
        checked={window.days.includes(dayOf(day))} onChange={event => onChange({ days: event.target.checked
          ? [...window.days, dayOf(day)] : window.days.filter(item => item !== dayOf(day)) })} />{weekdays[day].slice(0, 3)}</label>)}
    </div>
    <div className="connection-form-grid">
      <label>From<input type="time" required value={window.start} onChange={event => onChange({ start: event.target.value })} /></label>
      <label>To<input type="time" required value={window.end} onChange={event => onChange({ end: event.target.value })} />
        {overnight && <small>On the next day</small>}</label>
      <label className="connection-form-wide">Bulk transfers<select value={window.mode} onChange={event => onChange({ mode: event.target.value as TransferWindowDTO['mode'] })}>
        <option value="LIMIT">Slow down</option><option value="BLOCK">Block until the window ends</option></select></label>
      {window.mode === 'LIMIT' && <>
        <label>Bandwidth (MB/s)<input type="number" min={1} step="any" placeholder="No limit" required={window.maxFiles === null}
          value={window.maxBytesPerSecond === null ? '' : window.maxBytesPerSecond / megabyte}
          onChange={event => onChange({ maxBytesPerSecond: event.target.value === '' ? null : Math.round(Number(event.target.value) * megabyte) })} /></label>
        <label>Files at once<input type="number" min={1} max={64} step={1} placeholder="No limit" required={window.maxBytesPerSecond === null}
          value={window.maxFiles ?? ''} onChange={event => onChange({ maxFiles: wholeNumber(event.target.value) })} /></label>
      </>}
    </div>
  </fieldset>
}

/** Sets the hours in which archives and bulk recalls on a connection are slowed down or held. */
export function TransferLimits({ connection, limits, onClose }: {
  connection: Pick<StorageConnectionDTO, 'id' | 'name'>; limits?: TransferLimitsDTO; onClose: () => void
}) {
  const [zone, setZone] = useState(() => limits?.zone ?? localZone())
  const [windows, setWindows] = useState(() => (limits?.windows ?? []).map(editable))
  const save = useSaveTransferLimits(connection.id)

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    save.mutate({ zone, windows: windows.map(cleaned) }, { onSuccess: onClose })
  }

  return <Dialog title={`Transfer windows for ${connection.name}`} className="centered-form-dialog" onClose={() => { if (!save.isPending) onClose() }}>
    <form onSubmit={submit}>
      <div className="dialog-body">
        <p>Slow down or block archives and bulk recalls at set hours. Outside these windows they run at full speed.</p>
        {windows.map((window, index) => <WindowFields key={index} window={window} label={`Window ${index + 1}`}
          onChange={changes => setWindows(previous => previous.map((item, at) => at === index ? { ...item, ...changes } : item))}
          onRemove={() => setWindows(previous => previous.filter((_, at) => at !== index))} />)}
        <Button className="w-fit" icon="clock" disabled={windows.length >= maxWindows} onClick={() => setWindows(previous => [...previous, businessHours])}>
          {windows.length ? 'Add window' : 'Add business hours'}</Button>
        {windows.length > 0 && <>
          <label>Time zone<select value={zone} onChange={event => setZone(event.target.value)}>
            {timeZones(zone).map(name => <option key={name}>{name}</option>)}</select></label>
          <ul className="grid list-disc gap-1 pl-4 text-xs text-muted-foreground">
            <li>Bandwidth includes the reads that verify checksums. An archive that replaces files with links reads each one twice, so it finishes at about half this speed.</li>
            <li>When a block starts, files being copied finish first. Jobs continue on their own when it ends. New scans wait too.</li>
            <li>Opening an archived file always recalls it at full speed.</li>
          </ul>
        </>}
      </div>
      <div className="dialog-footer"><Button onClick={onClose} disabled={save.isPending}>Cancel</Button>
        <Button type="submit" variant="primary" disabled={save.isPending || (!windows.length && !limits)}>{save.isPending ? 'Saving…' : 'Save'}</Button></div>
    </form>
  </Dialog>
}
