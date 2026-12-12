import { useRef, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { queryKeys } from '../../api/hooks/queries'
import { connectorService } from '../../api/services/connectorService'
import type { AvailableConnectorDTO, InstalledConnectorDTO } from '../../api/types'
import type { ActivityMessage } from '../../shared/notifications/activity'
import { useActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { ConnectorList, mergeConnectors } from './ConnectorCatalog'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Dialog } from '../../shared/ui/feedback'
import { Card } from '../../shared/ui/layout'
import { ConnectorIcon } from '../../shared/ui/ConnectorIcon'
import { Badge, Button, Icon, bytes, date } from '../../shared/ui/primitives'

const overviewKey = ['admin', 'connectors'] as const

/** Instance-wide connector installation. Connectors run inside Koonj Server, so only administrators manage them. */
export function ConnectorSettings() {
  const client = useQueryClient()
  const upload = useRef<HTMLInputElement>(null)
  const [removing, setRemoving] = useState<InstalledConnectorDTO>()
  const { run } = useActivityNotifications()
  const overview = useQuery({ queryKey: overviewKey, queryFn: ({ signal }) => connectorService.getOverview(signal),
    meta: { errorTitle: 'Could not load connectors' } })
  // Each change reports its progress and result in Koonj's notification pop-up. A catalog install downloads the
  // bundle first, so it can take a minute or two.
  const change = useMutation({
    mutationFn: ({ started, failed, work }: { started: string; failed: string; work: () => Promise<ActivityMessage> }) =>
      run({ started, failed, complete: (message: ActivityMessage) => message }, work),
    onSuccess: () => setRemoving(undefined),
    onSettled: () => {
      void client.invalidateQueries({ queryKey: overviewKey })
      void client.invalidateQueries({ queryKey: queryKeys.connectors })
    },
  })

  if (!overview.data) return <ApiPageState loadingLabel="Loading connectors" error={overview.error ?? undefined}
    retry={() => void overview.refetch()} retrying={overview.isFetching} />
  const { installed, catalog, catalogError, catalogConfigured, uploadAllowed, unsignedAllowed } = overview.data
  const rows = mergeConnectors(installed, catalog)

  function uploadBundle(file: File) {
    change.mutate({ started: `Installing ${file.name}`, failed: `Could not install ${file.name}`, work: async () => {
      const result = await connectorService.upload(file)
      return { tone: 'success', title: `${result.displayName} ${result.version} installed`,
        detail: 'Enable it in each project that needs it.' }
    } })
  }

  function install(entry: AvailableConnectorDTO, upgrade: boolean) {
    const name = `${entry.displayName || entry.id} ${entry.version}`
    change.mutate({
      started: upgrade ? `Upgrading to ${name}` : `Installing ${name}`,
      failed: upgrade ? `Could not upgrade to ${name}` : `Could not install ${name}`,
      work: async () => {
        const result = upgrade ? await connectorService.upgrade(entry.id, entry.version)
          : await connectorService.install(entry.id, entry.version)
        return upgrade
          ? { tone: 'success', title: `Upgraded to ${result.displayName} ${result.version}`,
            detail: 'New jobs use it. Running jobs finish on the version they started with.' }
          : { tone: 'success', title: `${result.displayName} ${result.version} installed`,
            detail: 'Enable it in each project that needs it.' }
      },
    })
  }

  function remove(item: InstalledConnectorDTO) {
    const name = `${item.displayName} ${item.version}`
    change.mutate({ started: `Removing ${name}`, failed: `Could not remove ${name}`, work: async () => {
      await connectorService.remove(item.id, item.version)
      return { tone: 'success', title: `${name} removed`, detail: 'Jobs already using it finish first.' }
    } })
  }

  const status = <span>Bundles are verified against the trusted signing keys before they are installed.</span>

  return <>
    {unsignedAllowed && <Card tone="danger" title="Unsigned connectors are allowed"
      description="KOONJ_CONNECTOR_ALLOW_UNSIGNED is enabled. Use this only in development: any uploaded code would run inside Koonj Server." />}

    <Card id="connectors" title="Connectors" flush footer={status}
      description={<>Installed connectors and everything the catalog publishes. Projects enable installed connectors before
        they can create connections with them.{!catalogConfigured && <> Set <code className="text-xs">KOONJ_CONNECTOR_CATALOG_URL</code> to
        install from a catalog; offline deployments upload signed bundles.</>}</>}
      actions={uploadAllowed && <>
        <input ref={upload} type="file" accept=".zip,application/zip" className="sr-only" aria-label="Connector bundle"
          onChange={event => {
            const file = event.target.files?.[0]
            event.target.value = ''
            if (file) void uploadBundle(file)
          }} />
        <Button size="sm" icon="upload" disabled={change.isPending} onClick={() => upload.current?.click()}>Upload bundle</Button>
      </>}>
      {catalogError && <p className="border-b border-divider px-5 py-3 text-[13px] text-error" role="alert">Could not read the catalog: {catalogError}</p>}
      <ConnectorList rows={rows} busy={change.isPending}
        onRemove={item => { change.reset(); setRemoving(item) }}
        onInstall={install} />
    </Card>

    {removing && <Dialog title={`Remove ${removing.displayName} ${removing.version}`} onClose={() => { if (!change.isPending) setRemoving(undefined) }}>
      <div className="dialog-body grid gap-3 text-[13px]">
        <p>Koonj stops offering this version. Jobs already using it finish first.</p>
        {removing.inUse && (overview.data.installed.some(item => item.builtIn && item.id === removing.id)
          ? <p>Storage connections use this connector. Without a newer bundle they move to the built-in version {
            overview.data.installed.find(item => item.builtIn && item.id === removing.id)?.version}.</p>
          : <p>Storage connections use this connector. Koonj refuses to remove its last version until they are deleted.</p>)}
        {change.error && <p className="text-error" role="alert">{change.error.message}</p>}
      </div>
      <div className="dialog-footer">
        <Button disabled={change.isPending} onClick={() => setRemoving(undefined)}>Cancel</Button>
        <Button variant="danger" disabled={change.isPending} onClick={() => remove(removing)}>
          {change.isPending ? 'Removing…' : 'Remove'}</Button>
      </div>
    </Dialog>}
  </>
}

/** Which installed connectors this project can use. */
/** The public catalog site, where anyone can browse and download signed connector bundles. */
const connectorCatalogSite = 'https://storage-connectors.appsthatmatter.uk'

export function ProjectConnectorSettings({ canEnable }: { canEnable: boolean }) {
  const client = useQueryClient()
  const connectors = useQuery({ queryKey: [...queryKeys.connectors, { enabledOnly: false }],
    queryFn: ({ signal }) => connectorService.getProjectConnectors(false, signal) })
  const toggle = useMutation({
    mutationFn: ({ id, enabled }: { id: string; enabled: boolean }) => connectorService.setEnabled(id, enabled),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.connectors }),
  })
  return <Card id="project-connectors" title="Storage connectors" flush
    description={<>Connectors this project can use for new storage connections. Built-in connectors are always available.
      Browse every published connector in the{' '}
      <a className="inline-flex items-center gap-1 font-medium text-foreground underline underline-offset-2" href={connectorCatalogSite}
        target="_blank" rel="noopener noreferrer">storage connector catalog<Icon name="external" size={12} /><span className="sr-only">(opens in a new tab)</span></a>.</>}
    footer={toggle.error ? <span className="text-error" role="alert">{toggle.error.message}</span> : undefined}>
    {!connectors.data ? <ApiPageState loadingLabel="Loading storage connectors" error={connectors.error ?? undefined}
      retry={() => void connectors.refetch()} retrying={connectors.isFetching} />
      : <ul className="divide-y divide-divider">{connectors.data.map(item => <li key={item.id} className="flex flex-wrap items-center gap-3 px-5 py-3">
        <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
          <ConnectorIcon connectorId={item.id} kind={item.descriptor.capabilities.kind} /></span>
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
