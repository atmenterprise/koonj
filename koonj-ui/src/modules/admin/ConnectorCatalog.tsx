import type { ReactNode } from 'react'
import type { AvailableConnectorDTO } from '../../api/types'
import { EmptyState } from '../../shared/ui/layout'
import { Badge, Button, Icon, buttonVariants, bytes } from '../../shared/ui/primitives'
import { cn } from '../../lib/utils'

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

export interface CatalogGroup {
  id: string
  displayName: string
  latest: AvailableConnectorDTO
  versions: AvailableConnectorDTO[]
}

/** Catalog entries grouped per connector, newest version first; connectors by display name. */
export function groupCatalog(entries: AvailableConnectorDTO[]): CatalogGroup[] {
  const groups = new Map<string, AvailableConnectorDTO[]>()
  for (const entry of entries) groups.set(entry.id, [...groups.get(entry.id) ?? [], entry])
  return [...groups.entries()].map(([id, versions]) => {
    const sorted = [...versions].sort((a, b) => compareVersions(b.version, a.version))
    return { id, displayName: sorted[0].displayName || id, latest: sorted[0], versions: sorted }
  }).sort((a, b) => a.displayName.localeCompare(b.displayName))
}

/** Only HTTPS locations are offered as links; the server already refuses anything else. */
function safeUrl(url: string | null) {
  if (!url) return null
  try {
    return new URL(url).protocol === 'https:' ? url : null
  } catch {
    return null
  }
}

function summary(entry: AvailableConnectorDTO) {
  const capabilities = entry.descriptor?.capabilities
  const presets = entry.descriptor?.presets.map(preset => preset.displayName) ?? []
  return [capabilities && (capabilities.kind === 'OBJECT' ? 'Object storage' : 'Mounted storage'),
    capabilities?.archiveSource && 'archive source', capabilities?.archiveTarget && 'archive target',
    capabilities?.coldTiers && 'cold tiers', presets.length > 1 && presets.join(', ')].filter(Boolean).join(' · ')
}

/**
 * Every bundle in the signed catalog. Download links go straight to the bundle's published location, such as a
 * GitHub release asset; Koonj does not relay the file. With {@code onInstall}, versions this instance does not have
 * can be installed.
 */
export function ConnectorCatalogList({ entries, empty, onInstall, busy }: {
  entries: AvailableConnectorDTO[]
  empty: ReactNode
  onInstall?: (entry: AvailableConnectorDTO) => void
  busy?: boolean
}) {
  const groups = groupCatalog(entries)
  if (!groups.length) return <>{empty}</>
  return <ul className="divide-y divide-divider">{groups.map(group => <li key={group.id} className="grid gap-2 px-5 py-3">
    <div className="flex items-center gap-3">
      <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
        <Icon name={group.latest.descriptor?.capabilities.kind === 'OBJECT' ? 'cloud' : 'drive'} size={15} /></span>
      <span className="grid min-w-0 flex-1">
        <strong className="truncate text-[13px] font-medium">{group.displayName} <code className="font-normal text-muted-foreground">{group.id}</code></strong>
        <span className="text-xs text-muted-foreground">{summary(group.latest)}</span>
      </span>
    </div>
    <ul className="grid gap-1 pl-11" aria-label={`${group.displayName} versions`}>{group.versions.map((entry, index) => {
      const url = safeUrl(entry.downloadUrl)
      return <li key={entry.version} className="flex flex-wrap items-center gap-x-3 gap-y-1 text-xs">
        <span className="min-w-24 font-medium text-foreground">{entry.version}</span>
        {index === 0 && <Badge tone="blue">Latest</Badge>}
        {entry.installed && <Badge tone="green" dot>Installed</Badge>}
        {!entry.compatible && <Badge tone="yellow">Needs a newer Koonj</Badge>}
        <span className="text-muted-foreground">{bytes(entry.sizeBytes)}</span>
        <span className="text-muted-foreground">{entry.signerKeyId ? `Signed by ${entry.signerKeyId}` : 'Unsigned'}</span>
        <code className="text-muted-foreground" title={`SHA-256 ${entry.sha256}`}>{entry.sha256.slice(0, 12)}…</code>
        <span className="ml-auto flex gap-2">
          {url && <a className={cn(buttonVariants({ size: 'sm' }))} href={url} target="_blank" rel="noopener noreferrer"
            aria-label={`Download ${group.displayName} ${entry.version}`}><Icon name="download" size={14} />Download</a>}
          {onInstall && !entry.installed && entry.compatible && <Button size="sm" icon="plus" disabled={busy}
            onClick={() => onInstall(entry)}>Install</Button>}
        </span>
      </li>
    })}</ul>
  </li>)}</ul>
}

export function CatalogEmpty({ configured }: { configured: boolean }) {
  return <EmptyState icon="layers" className="py-6" title={configured ? 'The catalog lists no connectors' : 'No catalog configured'} />
}
