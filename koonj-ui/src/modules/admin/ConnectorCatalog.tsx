import type { AvailableConnectorDTO, ConnectorDescriptorDTO, ConnectorSource, InstalledConnectorDTO } from '../../api/types'
import { Badge, Button, Icon, buttonVariants, bytes, date } from '../../shared/ui/primitives'
import { cn } from '../../lib/utils'
import { ConnectorIcon } from '../../shared/ui/ConnectorIcon'

/** Semantic-version order: numbers compared numerically, a pre-release before its release, build metadata ignored. */
export function compareVersions(a: string, b: string) {
  const split = (v: string) => {
    const [core, pre] = v.split('+')[0].split(/-(.*)/s)
    return [core.split('.'), pre ? pre.split('.') : []] as const
  }
  const part = (x: string, y: string) => {
    const [nx, ny] = [/^\d+$/.test(x), /^\d+$/.test(y)]
    if (nx && ny) return Math.sign(Number(x) - Number(y))
    if (nx !== ny) return nx ? -1 : 1
    return x < y ? -1 : x > y ? 1 : 0
  }
  const [[ca, pa], [cb, pb]] = [split(a), split(b)]
  for (let i = 0; i < Math.max(ca.length, cb.length); i++) {
    const c = part(ca[i] ?? '0', cb[i] ?? '0')
    if (c) return c
  }
  if (!pa.length || !pb.length) return pa.length ? -1 : pb.length ? 1 : 0
  for (let i = 0; i < Math.max(pa.length, pb.length); i++) {
    if (pa[i] === undefined) return -1
    if (pb[i] === undefined) return 1
    const c = part(pa[i], pb[i])
    if (c) return c
  }
  return 0
}

/** One connector on the administration page: what this instance has, and what the catalog offers. */
export interface ConnectorRow {
  id: string
  displayName: string
  descriptor: ConnectorDescriptorDTO | null
  /** Installed versions, built-in first, then newest first. Empty when the connector is only in the catalog. */
  installed: InstalledConnectorDTO[]
  /** Catalog versions, newest first. */
  available: AvailableConnectorDTO[]
  /** The newest compatible catalog version: newer than every installed version, or any when nothing is installed. */
  offer?: AvailableConnectorDTO
}

/** Installed connectors and catalog connectors as one list: installed ones first, then by name. */
export function mergeConnectors(installed: InstalledConnectorDTO[], catalog: AvailableConnectorDTO[]): ConnectorRow[] {
  const rows = new Map<string, ConnectorRow>()
  const row = (id: string, displayName: string) => rows.get(id) ?? rows.set(id,
    { id, displayName: displayName || id, descriptor: null, installed: [], available: [] }).get(id)!
  for (const item of installed) {
    const current = row(item.id, item.displayName)
    current.installed.push(item)
    current.descriptor ??= item.descriptor
  }
  for (const entry of catalog) row(entry.id, entry.displayName).available.push(entry)
  for (const current of rows.values()) {
    current.installed.sort((a, b) => Number(b.builtIn) - Number(a.builtIn) || compareVersions(b.version, a.version))
    current.available.sort((a, b) => compareVersions(b.version, a.version))
    current.descriptor ??= current.available.find(entry => entry.descriptor)?.descriptor ?? null
    const newest = current.installed.map(item => item.version).sort(compareVersions).at(-1)
    current.offer = current.available.find(entry => entry.compatible && !entry.installed
      && (!newest || compareVersions(entry.version, newest) > 0))
  }
  return [...rows.values()].sort((a, b) => Number(!a.installed.length) - Number(!b.installed.length)
    || a.displayName.localeCompare(b.displayName))
}

/** Only HTTPS locations are offered as links; the server already refuses anything else. */
export function safeUrl(url: string | null) {
  if (!url) return null
  try {
    return new URL(url).protocol === 'https:' ? url : null
  } catch {
    return null
  }
}

const sources: Record<ConnectorSource, { label: string; tone: 'neutral' | 'blue' | 'yellow' }> = {
  BUILT_IN: { label: 'Built in', tone: 'neutral' },
  BOOTSTRAP: { label: 'Shipped with Koonj', tone: 'neutral' },
  CATALOG: { label: 'Catalog', tone: 'blue' },
  UPLOAD: { label: 'Uploaded', tone: 'yellow' },
}

function summary(descriptor: ConnectorDescriptorDTO | null) {
  if (!descriptor) return ''
  const { kind, archiveSource, archiveTarget, coldTiers } = descriptor.capabilities
  return [kind === 'OBJECT' ? 'Object storage' : 'Mounted storage', archiveSource && 'archive source',
    archiveTarget && 'archive target', coldTiers && 'cold tiers',
    descriptor.presets.length > 1 && descriptor.presets.map(preset => preset.displayName).join(', ')]
    .filter(Boolean).join(' · ')
}

function DownloadLink({ entry, name }: { entry: AvailableConnectorDTO; name: string }) {
  const url = safeUrl(entry.downloadUrl)
  return url ? <a className={cn(buttonVariants({ size: 'sm', variant: 'quiet' }))} href={url} target="_blank" rel="noopener noreferrer"
    aria-label={`Download ${name} ${entry.version}`}><Icon name="download" size={14} />Download</a> : null
}

/**
 * Every connector: installed ones with their versions, Upgrade and Remove; the rest with Install and Download.
 * Downloads go straight to the bundle's published location, such as a GitHub release asset.
 */
export function ConnectorList({ rows, busy, onInstall, onRemove }: {
  rows: ConnectorRow[]
  busy?: boolean
  onInstall: (entry: AvailableConnectorDTO, upgrade: boolean) => void
  onRemove: (item: InstalledConnectorDTO) => void
}) {
  return <ul className="divide-y divide-divider">{rows.map(row => {
    const isInstalled = row.installed.length > 0
    const latest = row.available[0]
    const others = row.available.filter(entry => entry !== row.offer && !entry.installed)
    return <li key={row.id} className="grid gap-2 px-5 py-3">
      <div className="flex flex-wrap items-center gap-3">
        <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
          <ConnectorIcon connectorId={row.id} kind={row.descriptor?.capabilities.kind} /></span>
        <span className="grid min-w-0 flex-1">
          <strong className="truncate text-[13px] font-medium">{row.displayName} <code className="font-normal text-muted-foreground">{row.id}</code></strong>
          <span className="text-xs text-muted-foreground">{summary(row.descriptor)}</span>
        </span>
        {isInstalled ? <>
          {row.installed.some(item => item.inUse) && <Badge tone="green" dot>In use</Badge>}
          {row.offer && <Button size="sm" icon="download" disabled={busy}
            onClick={() => onInstall(row.offer!, true)}>Upgrade to {row.offer.version}</Button>}
        </> : <>
          <Badge>Not installed</Badge>
          {latest && !latest.compatible && !row.offer && <Badge tone="yellow">Needs a newer Koonj</Badge>}
          {row.offer && <>
            <DownloadLink entry={row.offer} name={row.displayName} />
            <Button size="sm" icon="plus" disabled={busy} onClick={() => onInstall(row.offer!, false)}>Install {row.offer.version}</Button>
          </>}
        </>}
      </div>

      {isInstalled && <ul className="grid gap-1 pl-11" aria-label={`${row.displayName} installed versions`}>{row.installed.map(item =>
        <li key={item.version + item.source} className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs">
          <span className="min-w-24 font-medium text-foreground">{item.version}</span>
          <Badge tone={sources[item.source].tone}>{sources[item.source].label}</Badge>
          {item.installedAt && <span className="text-muted-foreground">Installed {date(item.installedAt)}</span>}
          {item.signerKeyId && <span className="text-muted-foreground">Signed by {item.signerKeyId}</span>}
          {item.sizeBytes > 0 && <span className="text-muted-foreground">{bytes(item.sizeBytes)}</span>}
          {!item.builtIn && <Button size="sm" variant="quiet" className="ml-auto" disabled={busy}
            onClick={() => onRemove(item)}>Remove</Button>}
        </li>)}</ul>}

      {others.length > 0 && <details className="pl-11 text-xs">
        <summary className="cursor-pointer text-muted-foreground hover:text-foreground">
          Other catalog versions ({others.length})</summary>
        <ul className="mt-1 grid gap-1" aria-label={`${row.displayName} catalog versions`}>{others.map(entry =>
          <li key={entry.version} className="flex flex-wrap items-center gap-x-3 gap-y-1">
            <span className="min-w-24 font-medium text-foreground">{entry.version}</span>
            {!entry.compatible && <Badge tone="yellow">Needs a newer Koonj</Badge>}
            <span className="text-muted-foreground">{bytes(entry.sizeBytes)}</span>
            <span className="text-muted-foreground">{entry.signerKeyId ? `Signed by ${entry.signerKeyId}` : 'Unsigned'}</span>
            <code className="text-muted-foreground" title={`SHA-256 ${entry.sha256}`}>{entry.sha256.slice(0, 12)}…</code>
            <span className="ml-auto flex gap-2">
              <DownloadLink entry={entry} name={row.displayName} />
              {entry.compatible && <Button size="sm" icon="plus" disabled={busy} onClick={() => onInstall(entry, isInstalled)}>Install</Button>}
            </span>
          </li>)}</ul>
      </details>}
    </li>
  })}</ul>
}
