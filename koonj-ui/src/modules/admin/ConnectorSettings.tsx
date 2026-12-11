import { useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../api/hooks/queries'
import { connectorService } from '../../api/services/connectorService'
import type { AvailableConnectorDTO, ConnectorSource, InstalledConnectorDTO } from '../../api/types'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Dialog } from '../../shared/ui/feedback'
import { Card, EmptyState } from '../../shared/ui/layout'
import { Badge, Button, Icon, bytes, date } from '../../shared/ui/primitives'

const overviewKey = ['admin', 'connectors'] as const
const sources: Record<ConnectorSource, { label: string; tone: string }> = {
  BUILT_IN: { label: 'Built in', tone: 'neutral' },
  BOOTSTRAP: { label: 'Shipped with Koonj', tone: 'neutral' },
  CATALOG: { label: 'Catalog', tone: 'blue' },
  UPLOAD: { label: 'Uploaded', tone: 'yellow' },
}

/** Orders versions such as 1.10.0 after 1.9.0. Pre-release ordering is left to the server. */
function newer(candidate: string, current: string) {
  const parts = (version: string) => version.split(/[-+]/)[0].split('.').map(Number)
  const [a, b] = [parts(candidate), parts(current)]
  for (let i = 0; i < Math.max(a.length, b.length); i++) {
    if ((a[i] ?? 0) !== (b[i] ?? 0)) return (a[i] ?? 0) > (b[i] ?? 0)
  }
  return false
}

function capabilities(connector: { descriptor: InstalledConnectorDTO['descriptor'] }) {
  const { kind, coldTiers, archiveSource, archiveTarget } = connector.descriptor.capabilities
  return [kind === 'OBJECT' ? 'Object storage' : 'Mounted storage', archiveSource && 'archive source',
    archiveTarget && 'archive target', coldTiers && 'cold tiers'].filter(Boolean).join(' · ')
}

/** Instance-wide connector installation. Connectors run inside Koonj Server, so only administrators manage them. */
export function ConnectorSettings() {
  const client = useQueryClient()
  const upload = useRef<HTMLInputElement>(null)
  const [removing, setRemoving] = useState<InstalledConnectorDTO>()
  const [done, setDone] = useState<string>()
  const overview = useQuery({ queryKey: overviewKey, queryFn: ({ signal }) => connectorService.getOverview(signal),
    meta: { errorTitle: 'Could not load connectors' } })
  const change = useMutation({
    mutationFn: async (work: () => Promise<string>) => work(),
    onSuccess: message => {
      setDone(message)
      setRemoving(undefined)
      void client.invalidateQueries({ queryKey: overviewKey })
      void client.invalidateQueries({ queryKey: queryKeys.connectors })
    },
  })

  if (!overview.data) return <ApiPageState loadingLabel="Loading connectors" error={overview.error ?? undefined}
    retry={() => void overview.refetch()} retrying={overview.isFetching} />
  const { installed, catalog, catalogError, catalogConfigured, uploadAllowed, unsignedAllowed } = overview.data
  const installedIds = new Set(installed.map(item => item.id))
  const latest = new Map<string, AvailableConnectorDTO>()
  for (const entry of catalog) {
    const current = latest.get(entry.id)
    if (entry.compatible && (!current || newer(entry.version, current.version))) latest.set(entry.id, entry)
  }
  const newestInstalled = new Map<string, string>()
  for (const item of installed) {
    const current = newestInstalled.get(item.id)
    if (!current || newer(item.version, current)) newestInstalled.set(item.id, item.version)
  }
  const available = [...latest.values()].filter(entry => !installedIds.has(entry.id))

  async function uploadBundle(file: File) {
    change.mutate(async () => {
      const result = await connectorService.upload(file)
      return `Installed ${result.displayName} ${result.version}.`
    })
  }

  const status = <span role="status" className={change.error ? 'text-error' : done ? 'text-positive' : undefined}>
    {change.isPending ? 'Working…' : change.error ? change.error.message : done
      ?? 'Bundles are verified against the trusted signing keys before they are installed.'}</span>

  return <>
    {unsignedAllowed && <Card tone="danger" title="Unsigned connectors are allowed"
      description="KOONJ_CONNECTOR_ALLOW_UNSIGNED is enabled. Use this only in development: any uploaded code would run inside Koonj Server." />}

    <Card id="connectors-installed" title="Installed connectors" flush footer={status}
      description="Projects enable installed connectors before they can create connections with them."
      actions={uploadAllowed && <>
        <input ref={upload} type="file" accept=".zip,application/zip" className="sr-only" aria-label="Connector bundle"
          onChange={event => {
            const file = event.target.files?.[0]
            event.target.value = ''
            if (file) void uploadBundle(file)
          }} />
        <Button size="sm" icon="upload" disabled={change.isPending} onClick={() => upload.current?.click()}>Upload bundle</Button>
      </>}>
      <ul className="divide-y divide-divider">{installed.map(item => {
        const upgrade = latest.get(item.id)
        const canUpgrade = !item.builtIn && upgrade && item.version === newestInstalled.get(item.id)
          && newer(upgrade.version, item.version)
        return <li key={item.id + '@' + item.version} className="flex flex-wrap items-center gap-3 px-5 py-3">
          <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
            <Icon name={item.descriptor.capabilities.kind === 'OBJECT' ? 'cloud' : 'drive'} size={15} /></span>
          <span className="grid min-w-0 flex-1">
            <strong className="truncate text-[13px] font-medium">{item.displayName} <span className="font-normal text-muted-foreground">{item.version}</span></strong>
            <span className="text-xs text-muted-foreground">{capabilities(item)}
              {item.installedAt && ` · Installed ${date(item.installedAt)}`}
              {item.signerKeyId && ` · Signed by ${item.signerKeyId}`}
              {item.sizeBytes > 0 && ` · ${bytes(item.sizeBytes)}`}</span>
          </span>
          <Badge tone={sources[item.source].tone}>{sources[item.source].label}</Badge>
          {item.inUse && <Badge tone="green" dot>In use</Badge>}
          {canUpgrade && <Button size="sm" icon="download" disabled={change.isPending}
            onClick={() => change.mutate(async () => {
              const result = await connectorService.upgrade(item.id, upgrade.version)
              return `Installed ${result.displayName} ${result.version}. Running jobs finish on ${item.version}.`
            })}>Upgrade to {upgrade.version}</Button>}
          {!item.builtIn && <Button size="sm" variant="quiet" disabled={change.isPending}
            onClick={() => { change.reset(); setRemoving(item) }}>Remove</Button>}
        </li>
      })}</ul>
    </Card>

    <Card id="connectors-catalog" title="Connector catalog" flush
      description={catalogConfigured ? 'Signed connectors published for this release of Koonj.'
        : <>Set <code className="text-xs">KOONJ_CONNECTOR_CATALOG_URL</code> to install connectors from a catalog. Offline deployments upload signed bundles instead.</>}>
      {catalogError ? <p className="px-5 py-4 text-[13px] text-error" role="alert">Could not read the catalog: {catalogError}</p>
        : available.length ? <ul className="divide-y divide-divider">{available.map(entry =>
          <li key={entry.id} className="flex flex-wrap items-center gap-3 px-5 py-3">
            <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
              <Icon name={entry.descriptor.capabilities.kind === 'OBJECT' ? 'cloud' : 'drive'} size={15} /></span>
            <span className="grid min-w-0 flex-1">
              <strong className="truncate text-[13px] font-medium">{entry.displayName} <span className="font-normal text-muted-foreground">{entry.version}</span></strong>
              <span className="text-xs text-muted-foreground">{capabilities(entry)} · {bytes(entry.sizeBytes)}
                {entry.descriptor.presets.length > 1 && ` · ${entry.descriptor.presets.map(preset => preset.displayName).join(', ')}`}</span>
            </span>
            <Button size="sm" icon="plus" disabled={change.isPending} onClick={() => change.mutate(async () => {
              const result = await connectorService.install(entry.id, entry.version)
              return `Installed ${result.displayName} ${result.version}. Enable it in each project that needs it.`
            })}>Install</Button>
          </li>)}</ul>
          : <EmptyState icon="layers" className="py-6" title={catalogConfigured ? 'Every catalog connector is installed' : 'No catalog configured'} />}
    </Card>

    {removing && <Dialog title={`Remove ${removing.displayName} ${removing.version}`} onClose={() => { if (!change.isPending) setRemoving(undefined) }}>
      <div className="dialog-body grid gap-3 text-[13px]">
        <p>Koonj stops offering this version. Jobs already using it finish first.</p>
        {removing.inUse && <p>Storage connections use this connector. Koonj refuses to remove its last version until they are deleted.</p>}
        {change.error && <p className="text-error" role="alert">{change.error.message}</p>}
      </div>
      <div className="dialog-footer">
        <Button disabled={change.isPending} onClick={() => setRemoving(undefined)}>Cancel</Button>
        <Button variant="danger" disabled={change.isPending} onClick={() => change.mutate(async () => {
          await connectorService.remove(removing.id, removing.version)
          return `Removed ${removing.displayName} ${removing.version}.`
        })}>{change.isPending ? 'Removing…' : 'Remove'}</Button>
      </div>
    </Dialog>}
  </>
}

/** Which installed connectors this project can use. */
export function ProjectConnectorSettings({ canEnable }: { canEnable: boolean }) {
  const client = useQueryClient()
  const connectors = useQuery({ queryKey: [...queryKeys.connectors, { enabledOnly: false }],
    queryFn: ({ signal }) => connectorService.getProjectConnectors(false, signal) })
  const toggle = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => connectorService.setEnabled(id, enabled),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.connectors }),
  })
  return <Card id="project-connectors" title="Storage connectors" flush
    description="Connectors this project can use for new storage connections. Built-in connectors are always available."
    footer={toggle.error ? <span className="text-error" role="alert">{toggle.error.message}</span> : undefined}>
    {!connectors.data ? <ApiPageState loadingLabel="Loading storage connectors" error={connectors.error ?? undefined}
      retry={() => void connectors.refetch()} retrying={connectors.isFetching} />
      : <ul className="divide-y divide-divider">{connectors.data.map(item => <li key={item.id} className="flex flex-wrap items-center gap-3 px-5 py-3">
        <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
          <Icon name={item.descriptor.capabilities.kind === 'OBJECT' ? 'cloud' : 'drive'} size={15} /></span>
        <span className="grid min-w-0 flex-1">
          <strong className="truncate text-[13px] font-medium">{item.displayName}</strong>
          <span className="text-xs text-muted-foreground">{item.descriptor.presets.map(preset => preset.displayName).join(', ')}
            {` · ${item.pinnedVersion ? 'Pinned to ' + item.pinnedVersion : 'Version ' + item.version}`}</span>
        </span>
        {item.builtIn ? <Badge>Built in</Badge>
          : <label className="check-label text-[13px]"><input type="checkbox" checked={item.enabled}
            disabled={!canEnable || toggle.isPending} onChange={event => toggle.mutate({ id: item.id, enabled: event.target.checked })} />
            Enabled</label>}
      </li>)}</ul>}
  </Card>
}
