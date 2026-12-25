import { useRef, useState, type FormEvent, type ReactNode } from 'react'
import { useSavePolicy } from '../../api/hooks/mutations'
import { usePolicyChannels, usePolicyPreview } from '../../api/hooks/queries'
import { isObjectStorage } from '../../api/mappers'
import { fileCategories, type CatalogLocationDTO, type FileActivity, type PolicyDefinition, type PolicyDTO, type PolicyEvent, type PolicyRequest } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { Dialog } from '../../shared/ui/feedback'
import { Button } from '../../shared/ui/primitives'
import { ArchiveOptions } from '../catalog/ArchiveOptions'
import { transferTargets } from '../catalog/transferSelection'
import { basisChoices, categories } from '../insights/insightsView'
import { eventLabels, isPurge } from './policy'
import { PolicyPreview } from './PolicyPreview'
import { describeSchedule, fromCron, lastDay, localZone, timeZones, toCron, weekdays, type Schedule, type Weekday } from './schedule'

const emptyDefinition: PolicyDefinition = {
  operation: 'ARCHIVE', sourceConnectionId: '', targetConnectionId: '', folder: null, categories: [], minBytes: null, maxBytes: null,
  minAgeDays: 90, maxAgeDays: null, basis: 'ACTIVITY', archiveMode: 'COPY', storageClass: 'STANDARD', scanFirst: true,
  maxFiles: null, maxTransferBytes: null, channelIds: [], notifyOn: ['SUCCEEDED', 'FAILED'],
}
const units = { MB: 1000 ** 2, GB: 1000 ** 3, TB: 1000 ** 4 } as const
type Unit = keyof typeof units

const toggled = <T,>(values: T[], value: T, on: boolean) => on ? [...values, value] : values.filter(item => item !== value)
const wholeNumber = (value: string) => value === '' ? null : Number(value)

/** A size in MB, GB or TB. Empty means no limit. */
function SizeInput({ label, value, onChange }: { label: string; value: number | null; onChange: (value: number | null) => void }) {
  const [unit, setUnit] = useState<Unit>(() => value && value % units.TB === 0 ? 'TB' : value && value % units.GB === 0 ? 'GB' : 'MB')
  const [amount, setAmount] = useState(value === null ? '' : String(value / units[unit]))
  function change(nextAmount: string, nextUnit: Unit) {
    setAmount(nextAmount)
    setUnit(nextUnit)
    onChange(nextAmount === '' ? null : Math.round(Number(nextAmount) * units[nextUnit]))
  }
  return <label>{label}<span className="grid grid-cols-[minmax(0,1fr)_80px] gap-2">
    <input type="number" min={0.000001} step="any" placeholder="Any" value={amount} onChange={event => change(event.target.value, unit)} />
    <select aria-label={label + ' unit'} value={unit} onChange={event => change(amount, event.target.value as Unit)}>
      {Object.keys(units).map(name => <option key={name}>{name}</option>)}</select></span></label>
}

function NumberInput({ label, hint, value, onChange, required, max }: {
  label: string; hint?: string; value: number | null; onChange: (value: number | null) => void; required?: boolean; max?: number
}) {
  return <label>{label}<input type="number" min={1} max={max} step={1} required={required} placeholder={required ? undefined : 'Any'}
    value={value ?? ''} onChange={event => onChange(wholeNumber(event.target.value))} />{hint && <small>{hint}</small>}</label>
}

function Section({ title, children }: { title: string; children: ReactNode }) {
  return <fieldset className="grid min-w-0 gap-3 border-0 border-t border-border p-0 pt-4">
    <legend className="float-left w-full text-[13px] font-semibold">{title}</legend>{children}</fieldset>
}

function ScheduleFields({ schedule, onChange, zone, onZoneChange }: {
  schedule: Schedule; onChange: (schedule: Schedule) => void; zone: string; onZoneChange: (zone: string) => void
}) {
  const time = schedule.kind === 'CUSTOM' ? '02:00' : schedule.time
  function choose(kind: Schedule['kind']) {
    onChange(kind === 'DAILY' ? { kind, time } : kind === 'WEEKLY' ? { kind, time, days: ['SAT'] }
      : kind === 'MONTHLY' ? { kind, time, day: '1' } : { kind, cron: toCron(schedule) })
  }
  return <>
    <div className="connection-form-grid">
      <label>Repeat<select value={schedule.kind} onChange={event => choose(event.target.value as Schedule['kind'])}>
        <option value="DAILY">Daily</option><option value="WEEKLY">Weekly</option><option value="MONTHLY">Monthly</option>
        <option value="CUSTOM">Advanced (cron)</option></select></label>
      {schedule.kind === 'CUSTOM' ? <label>Cron expression<input required maxLength={120} value={schedule.cron} spellCheck={false}
        onChange={event => onChange({ kind: 'CUSTOM', cron: event.target.value })} /><small>Second, minute, hour, day, month, weekday</small></label>
        : <label>Time<input type="time" required value={schedule.time} onChange={event => onChange({ ...schedule, time: event.target.value })} /></label>}
    </div>
    {schedule.kind === 'WEEKLY' && <div role="group" aria-label="Days" className="flex flex-wrap gap-x-4">
      {(Object.keys(weekdays) as Weekday[]).map(day => <label key={day} className="check-label"><input type="checkbox" checked={schedule.days.includes(day)}
        required={!schedule.days.length} aria-label={weekdays[day]}
        onChange={event => onChange({ ...schedule, days: toggled(schedule.days, day, event.target.checked) })} />{weekdays[day].slice(0, 3)}</label>)}</div>}
    {schedule.kind === 'MONTHLY' && <label>Day of the month<select value={schedule.day} onChange={event => onChange({ ...schedule, day: event.target.value })}>
      {Array.from({ length: 31 }, (_, index) => <option key={index} value={String(index + 1)}>{index + 1}</option>)}<option value={lastDay}>Last day</option></select>
      {Number(schedule.day) > 28 && <small>Months without this day are skipped.</small>}</label>}
    <label>Time zone<select value={zone} onChange={event => onZoneChange(event.target.value)}>
      {timeZones(zone).map(name => <option key={name}>{name}</option>)}</select><small>Runs must be at least 15 minutes apart.</small></label>
  </>
}

/** Creates or changes a policy. A purge can only be turned on after its preview was checked. */
export function PolicyEditor({ policy, enable, locations, onClose }: {
  policy?: PolicyDTO; enable?: boolean; locations: CatalogLocationDTO[]; onClose: () => void
}) {
  const { can } = usePermissions()
  const form = useRef<HTMLFormElement>(null)
  const [name, setName] = useState(policy?.name ?? '')
  const [enabled, setEnabled] = useState(enable ?? policy?.enabled ?? true)
  const [draft, setDraft] = useState(policy?.definition ?? emptyDefinition)
  const [schedule, setSchedule] = useState<Schedule>(() => policy ? fromCron(policy.cron) : { kind: 'DAILY', time: '02:00' })
  const [zone, setZone] = useState(() => policy?.zone ?? localZone())
  const [previewed, setPreviewed] = useState<Parameters<typeof usePolicyPreview>[0]>()
  const [approved, setApproved] = useState(false)
  const channels = usePolicyChannels()
  const preview = usePolicyPreview(previewed)
  const save = useSavePolicy()

  const change = (changes: Partial<PolicyDefinition>) => setDraft(previous => ({ ...previous, ...changes }))
  const archive = draft.operation === 'ARCHIVE'
  const sources = locations.filter(location => location.active && (archive
    ? !isObjectStorage(location) && location.role !== 'TARGET' : isObjectStorage(location)))
  const source = locations.find(location => location.id === draft.sourceConnectionId)
  const targets = source ? transferTargets(archive ? 'archive' : 'recall', source, locations) : []
  // A connection that was turned off is no longer offered, so the form asks for another one.
  const definition: PolicyDefinition = { ...draft, folder: draft.folder?.trim() || null,
    sourceConnectionId: sources.some(item => item.id === draft.sourceConnectionId) ? draft.sourceConnectionId : '',
    targetConnectionId: targets.some(item => item.id === draft.targetConnectionId) ? draft.targetConnectionId : targets.length === 1 ? targets[0].id : '' }
  const cron = toCron(schedule)
  const settings = { definition, cron, zone }
  const current = !!previewed && JSON.stringify(previewed) === JSON.stringify(settings)
  const needsApproval = enabled && isPurge(definition)

  function showPreview() {
    if (!form.current?.reportValidity()) return
    setApproved(false)
    if (current) void preview.refetch()
    else setPreviewed(settings)
  }
  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (needsApproval && !(current && preview.isSuccess && approved)) return
    save.mutate({ id: policy?.id, settings: { ...settings, name: name.trim(), enabled } satisfies PolicyRequest }, { onSuccess: onClose })
  }

  return <Dialog title={policy ? 'Edit policy' : 'New policy'} className="centered-form-dialog" onClose={() => { if (!save.isPending) onClose() }}>
    <form ref={form} onSubmit={submit}>
      <div className="dialog-body">
        <label>Name<input required maxLength={120} value={name} placeholder="Archive old footage" onChange={event => setName(event.target.value)} /></label>
        <div className="connection-form-grid">
          <label>Action<select value={draft.operation} onChange={event => change({ operation: event.target.value as PolicyDefinition['operation'],
            sourceConnectionId: '', targetConnectionId: '', minAgeDays: event.target.value === 'ARCHIVE' ? 90 : null, maxAgeDays: null, archiveMode: 'COPY' })}>
            <option value="ARCHIVE">Archive files</option><option value="RECALL">Recall files</option></select></label>
          <label>{archive ? 'Source' : 'Archive'}<select required value={definition.sourceConnectionId} onChange={event => change({ sourceConnectionId: event.target.value })}>
            <option value="" disabled>Choose a storage</option>
            {sources.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select></label>
          <label>Destination<select required disabled={!definition.sourceConnectionId} value={definition.targetConnectionId} onChange={event => change({ targetConnectionId: event.target.value })}>
            <option value="" disabled>Choose a destination</option>
            {targets.map(item => <option key={item.id} value={item.id}>{item.name}</option>)}</select></label>
          <label>Folder<input required={!archive} maxLength={4096} value={draft.folder ?? ''} placeholder={archive ? 'Whole source' : 'projects/2024'}
            onChange={event => change({ folder: event.target.value })} />{!archive && <small>The folder on the destination that held the files.</small>}</label>
        </div>

        <Section title="Files">
          <div className="connection-form-grid">
            {archive ? <>
              <NumberInput label="Unused for at least (days)" required max={36500} value={draft.minAgeDays} onChange={minAgeDays => change({ minAgeDays })} />
              <label>Age basis<select value={draft.basis} onChange={event => change({ basis: event.target.value as FileActivity })}>
                {(Object.keys(basisChoices) as FileActivity[]).map(basis => <option key={basis} value={basis}>{basisChoices[basis]}</option>)}</select></label>
            </> : <>
              <NumberInput label="Archived at least (days ago)" max={36500} value={draft.minAgeDays} onChange={minAgeDays => change({ minAgeDays })} />
              <NumberInput label="Archived at most (days ago)" max={36500} value={draft.maxAgeDays} onChange={maxAgeDays => change({ maxAgeDays })} />
            </>}
            <SizeInput label="Smallest size" value={draft.minBytes} onChange={minBytes => change({ minBytes })} />
            <SizeInput label="Largest size" value={draft.maxBytes} onChange={maxBytes => change({ maxBytes })} />
          </div>
          <div role="group" aria-label="File types" className="grid grid-cols-2 gap-x-4 sm:grid-cols-4">
            {fileCategories.map(category => <label key={category} className="check-label"><input type="checkbox" checked={draft.categories.includes(category)}
              onChange={event => change({ categories: toggled(draft.categories, category, event.target.checked) })} />{categories[category].label}</label>)}</div>
          <p className="text-xs text-muted-foreground">{draft.categories.length ? 'Only the selected types.' : 'Every file type. Select some to narrow the rule.'}</p>
        </Section>

        {archive && <Section title="Archive">
          <ArchiveOptions mode={draft.archiveMode} canPurge={can('TRANSFER_PURGE')} onModeChange={archiveMode => change({ archiveMode })}
            storageClass={draft.storageClass ?? 'STANDARD'} onStorageClassChange={storageClass => change({ storageClass })} />
          <label className="check-label"><input type="checkbox" checked={draft.scanFirst} onChange={event => change({ scanFirst: event.target.checked })} />
            Scan the source before each run, so that new files are found</label>
        </Section>}

        <Section title="Schedule"><ScheduleFields schedule={schedule} onChange={setSchedule} zone={zone} onZoneChange={setZone} /></Section>

        <Section title="Limits per run">
          <div className="connection-form-grid">
            <NumberInput label="Most files" value={draft.maxFiles} onChange={maxFiles => change({ maxFiles })} />
            <SizeInput label="Most data" value={draft.maxTransferBytes} onChange={maxTransferBytes => change({ maxTransferBytes })} />
          </div>
        </Section>

        <Section title="Notifications">
          {channels.isError ? <p className="text-[13px] text-error">Notification channels could not be loaded. <Button size="sm" onClick={() => void channels.refetch()}>Retry</Button></p>
            : channels.data && !channels.data.length ? <p className="text-[13px] text-muted-foreground">No channels yet. An administrator can add them under Integration.</p>
            : <div role="group" aria-label="Channels" className="flex flex-wrap gap-x-5">{channels.data?.map(channel => <label key={channel.id} className="check-label">
              <input type="checkbox" checked={draft.channelIds.includes(channel.id)}
                onChange={event => change({ channelIds: toggled(draft.channelIds, channel.id, event.target.checked) })} />
              {channel.name}{!channel.enabled && ' (disabled)'}</label>)}</div>}
          {draft.channelIds.length > 0 && <div role="group" aria-label="Notify when">
            {(Object.keys(eventLabels) as PolicyEvent[]).map(event => <label key={event} className="check-label"><input type="checkbox" checked={draft.notifyOn.includes(event)}
              onChange={({ target }) => change({ notifyOn: toggled(draft.notifyOn, event, target.checked) })} />{eventLabels[event]}</label>)}
            <p className="text-xs text-muted-foreground">Email channels write to the person who created the policy and to the channel's administrators.</p></div>}
        </Section>

        <Section title="Preview">
          <p className="text-[13px] text-muted-foreground">{schedule.kind === 'CUSTOM' ? '' : `${describeSchedule(cron)}. `}Check which files match before you save.</p>
          {current && <PolicyPreview policy={settings} preview={preview} />}
          <Button className="w-fit" icon="search" disabled={current && preview.isFetching} onClick={showPreview}>
            {current ? 'Count again' : previewed ? 'Preview the changes' : 'Preview'}</Button>
        </Section>
        <label className="check-label"><input type="checkbox" checked={enabled} onChange={event => setEnabled(event.target.checked)} />Run on schedule</label>
        {needsApproval && (current && preview.isSuccess
          ? <label className="check-label"><input type="checkbox" checked={approved} onChange={event => setApproved(event.target.checked)} />
            I checked the preview. Purge these files from the source on schedule.</label>
          : <p>Preview this policy first. It replaces files on the source with links.</p>)}
      </div>
      <div className="dialog-footer"><Button onClick={onClose} disabled={save.isPending}>Cancel</Button>
        <Button type="submit" variant="primary" disabled={save.isPending || (needsApproval && !(current && preview.isSuccess && approved))}>
          {save.isPending ? 'Saving…' : 'Save policy'}</Button></div>
    </form>
  </Dialog>
}
