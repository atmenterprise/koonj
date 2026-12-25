import { usePermissions } from '../../auth/WorkspacePermissions'
import { useState, type FormEvent } from 'react'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { queryKeys, useTemperaturePolicy } from '../../api/hooks/queries'
import { managementService, type TemperaturePolicy } from '../../api/services/managementService'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import type { Navigate } from '../../shared/ui/feedback'
import { Card, PageHeader, SectionHeading, SectionLayout, type SectionNavItem } from '../../shared/ui/layout'
import { Badge, Button, temperatureTone } from '../../shared/ui/primitives'
import { StorageConnectionsPage } from '../storage/StorageConnectionsPage'

type Section = 'connections' | 'policies'

/** HOT / WARM / COLD drawn on a time axis, so the effect of the thresholds is visible before saving. */
function TemperatureTimeline({ hot, cold }: { hot: number; cold: number }) {
  const valid = hot >= 1 && cold > hot
  const span = valid ? cold * 1.35 : 1
  const hotWidth = valid ? hot / span * 100 : 33
  const warmWidth = valid ? (cold - hot) / span * 100 : 34
  return <div aria-hidden="true" className="grid gap-2">
    <div className="flex h-9 overflow-hidden rounded-lg text-[11px] font-semibold tracking-wide">
      <span className="flex items-center bg-tone-red-bg px-2.5 text-tone-red-fg" style={{ width: hotWidth + '%' }}>HOT</span>
      <span className="flex items-center border-x-2 border-surface bg-tone-yellow-bg px-2.5 text-tone-yellow-fg" style={{ width: warmWidth + '%' }}>WARM</span>
      <span className="flex flex-1 items-center bg-tone-blue-bg px-2.5 text-tone-blue-fg">COLD</span>
    </div>
    <div className="relative h-4 text-[11px] text-muted-foreground tabular-nums">
      <span className="absolute left-0">Active today</span>
      {valid && <>
        <span className="absolute -translate-x-1/2" style={{ left: hotWidth + '%' }}>{hot}d</span>
        <span className="absolute -translate-x-1/2" style={{ left: hotWidth + warmWidth + '%' }}>{cold}d</span>
      </>}
    </div>
  </div>
}

function TemperatureEditor({ policy }: { policy: TemperaturePolicy }) {
  const client = useQueryClient()
  const [hotDays, setHotDays] = useState(String(policy.hotDays))
  const [coldDays, setColdDays] = useState(String(policy.coldDays))
  const hot = Number(hotDays)
  const cold = Number(coldDays)
  const valid = Number.isInteger(hot) && Number.isInteger(cold) && hot >= 1 && hot < cold && cold <= 36500
  const changed = hot !== policy.hotDays || cold !== policy.coldDays
  const save = useMutation({
    mutationFn: managementService.saveTemperaturePolicy,
    onSuccess: saved => client.setQueryData(queryKeys.temperaturePolicy, saved),
  })

  function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (valid && changed) save.mutate({ hotDays: hot, coldDays: cold })
  }
  const field = 'h-9 w-full px-3 tabular-nums'

  return <form onSubmit={submit}>
    <Card title="File temperature" description="Classify files by the time since they were last read or modified. Storage that does not report reads uses the modified date. The policy applies across the Catalog and helps you spot data to archive."
      footer={<>
        <span role="status" className={save.isError || !valid ? 'text-error' : save.isSuccess ? 'text-positive' : undefined}>
          {save.isError ? save.error.message : !valid ? 'Enter whole days with the warm threshold below the cold threshold.'
            : save.isSuccess && !changed ? 'Policy saved.' : changed ? 'You have unsaved changes.' : 'Thresholds are measured in days.'}
        </span>
        <div className="flex gap-2">
          {changed && <Button disabled={save.isPending} onClick={() => { save.reset(); setHotDays(String(policy.hotDays)); setColdDays(String(policy.coldDays)) }}>Reset</Button>}
          <Button type="submit" variant="primary" disabled={!valid || !changed || save.isPending}>{save.isPending ? 'Saving…' : 'Save policy'}</Button>
        </div>
      </>}>
      <div className="grid gap-5">
        <TemperatureTimeline hot={hot} cold={cold} />
        <div className="grid gap-4 sm:grid-cols-2">
          <label className="grid gap-1.5 text-[13px] font-medium">
            <span className="flex items-center gap-2"><Badge tone={temperatureTone.WARM}>WARM</Badge>starts after</span>
            <span className="relative"><input className={field} type="number" required min={1} max={36500} value={hotDays} disabled={save.isPending}
              onChange={event => { save.reset(); setHotDays(event.target.value) }} />
              <span className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2 text-xs text-muted-foreground">days</span></span>
            <small className="font-normal text-muted-foreground">Younger files are HOT.</small>
          </label>
          <label className="grid gap-1.5 text-[13px] font-medium">
            <span className="flex items-center gap-2"><Badge tone={temperatureTone.COLD}>COLD</Badge>starts after</span>
            <span className="relative"><input className={field} type="number" required min={2} max={36500} value={coldDays} disabled={save.isPending}
              onChange={event => { save.reset(); setColdDays(event.target.value) }} />
              <span className="pointer-events-none absolute top-1/2 right-3 -translate-y-1/2 text-xs text-muted-foreground">days</span></span>
            <small className="font-normal text-muted-foreground">Good candidates for archiving.</small>
          </label>
        </div>
      </div>
    </Card>
  </form>
}

function TemperaturePolicies() {
  const policy = useTemperaturePolicy()
  if (policy.isError) return <ApiPageState error={policy.error} loadingLabel="Loading temperature policy"
    retry={() => void policy.refetch()} retrying={policy.isFetching} />
  if (!policy.data) return <ApiPageState loadingLabel="Loading temperature policy" />
  return <TemperatureEditor policy={policy.data} />
}

export default function ManagementPage({ section, edit, navigate }: { section: string | null; edit: string | null; navigate: Navigate }) {
  const { can } = usePermissions()
  const storage = can('STORAGE_MANAGE')
  const editPolicies = can('POLICY_MANAGE')
  const items: SectionNavItem<Section>[] = [
    ...(storage ? [{ id: 'connections' as const, label: 'Storage connections', icon: 'server' as const, href: '/management' }] : []),
    ...(editPolicies ? [{ id: 'policies' as const, label: 'Rules & policies', icon: 'thermometer' as const, href: '/management?section=policies' }] : []),
  ]
  const active: Section = editPolicies && (section === 'policies' || !storage) ? 'policies' : 'connections'
  return <>
    <PageHeader title="Management" description="Manage the storage this project catalogs and the policies that apply to it." />
    <SectionLayout label="Management sections" items={items} active={active} navigate={navigate}>
      {active === 'policies' ? <>
        <SectionHeading title="Rules & policies" description="Workspace-wide rules for classifying cataloged data." />
        <TemperaturePolicies />
      </> : storage && <>
        <SectionHeading title="Storage connections" description="Local, SMB/NAS and S3-compatible locations that Koonj scans, archives to and recalls from." />
        <StorageConnectionsPage edit={edit} navigate={navigate} />
      </>}
    </SectionLayout>
  </>
}
