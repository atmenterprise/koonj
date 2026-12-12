import { useState } from 'react'
import type { ConnectorPresetDTO, ProjectConnectorDTO } from '../../api/types'
import { ConnectorIcon, hasBrandMark } from '../../shared/ui/ConnectorIcon'
import { Badge, Icon, type IconName } from '../../shared/ui/primitives'
import { cn } from '../../lib/utils'

/** One storage type people can pick: a connector preset, such as MinIO on the S3 connector. */
export interface StorageChoice {
  connector: ProjectConnectorDTO
  preset: ConnectorPresetDTO
}

/** Every preset of every connector the project can see, as storage types. */
export function storageChoices(connectors: ProjectConnectorDTO[]): StorageChoice[] {
  return connectors.flatMap(connector => connector.descriptor.presets.map(preset => ({ connector, preset })))
    .sort((a, b) => a.preset.displayName.localeCompare(b.preset.displayName))
}

export function matchesChoice(choice: StorageChoice, query: string) {
  const text = query.trim().toLowerCase()
  if (!text) return true
  return [choice.preset.displayName, choice.preset.id, choice.connector.displayName, choice.connector.id]
    .some(value => value.toLowerCase().includes(text))
}

/** Preset icons from connector descriptors, mapped onto Koonj's icon set. */
const presetIcons: Record<string, IconName> = {
  cloud: 'cloud', 'cloud-cog': 'cloud', server: 'server', 'hard-drive': 'drive', network: 'server', 'folder-tree': 'folder',
}

export function ChoiceIcon({ choice, size = 18 }: { choice: StorageChoice; size?: number }) {
  const { connector, preset } = choice
  if (hasBrandMark(connector.id, preset.id)) return <ConnectorIcon connectorId={connector.id} preset={preset.id} kind={null} size={size} />
  const icon = presetIcons[preset.icon]
  return icon ? <Icon name={icon} size={size} /> : <ConnectorIcon connectorId={null} kind={connector.descriptor.capabilities.kind} size={size} />
}

function Tile({ choice, onChoose }: { choice: StorageChoice; onChoose: (choice: StorageChoice) => void }) {
  const { connector, preset } = choice
  const subtitle = connector.displayName !== preset.displayName ? connector.displayName
    : connector.descriptor.capabilities.kind === 'OBJECT' ? 'Object storage' : 'Mounted storage'
  return <li>
    <button type="button" onClick={() => onChoose(choice)}
      className="group flex w-full items-center gap-3 rounded-xl border border-border bg-surface px-3 py-2.5 text-left transition hover:border-foreground/25 hover:bg-subtle focus-visible:outline-none focus-visible:ring-2 focus-visible:ring-ring">
      <span className="grid size-9 shrink-0 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground">
        <ChoiceIcon choice={choice} /></span>
      <span className="grid min-w-0 flex-1">
        <strong className="truncate text-[13px] font-medium">{preset.displayName}</strong>
        <span className="truncate text-xs text-muted-foreground">{subtitle}</span>
      </span>
      {connector.enabled ? <Icon name="chevron" size={15} className="text-muted-foreground opacity-0 transition group-hover:opacity-100" />
        : <Badge>Not enabled</Badge>}
    </button>
  </li>
}

function Group({ title, choices, onChoose }: { title: string; choices: StorageChoice[]; onChoose: (choice: StorageChoice) => void }) {
  if (!choices.length) return null
  return <section className="grid gap-2" aria-label={title}>
    <h3 className="text-xs font-medium text-muted-foreground">{title}</h3>
    <ul className="grid gap-2 sm:grid-cols-2">{choices.map(choice =>
      <Tile key={choice.connector.id + ':' + choice.preset.id} choice={choice} onChoose={onChoose} />)}</ul>
  </section>
}

/** The first step of adding a connection: pick the kind of storage. */
export function StoragePicker({ connectors, onChoose }: {
  connectors: ProjectConnectorDTO[]; onChoose: (choice: StorageChoice) => void
}) {
  const [query, setQuery] = useState('')
  const all = storageChoices(connectors)
  const shown = all.filter(choice => matchesChoice(choice, query))
  const enabled = shown.filter(choice => choice.connector.enabled)
  return <div className="grid gap-4">
    <p className="text-[13px] text-muted-foreground">Choose where the files live. You can test the connection before you save it.</p>
    {all.length > 6 && <label className="relative block">
      <span className="sr-only">Search storage types</span>
      <Icon name="search" size={15} className="pointer-events-none absolute top-1/2 left-3 -translate-y-1/2 text-muted-foreground" />
      <input type="search" value={query} onChange={event => setQuery(event.target.value)} autoFocus
        placeholder="Search storage types, such as S3, NFS or Azure" className="w-full pl-9" />
    </label>}
    <Group title="Cloud and object storage" onChoose={onChoose}
      choices={enabled.filter(choice => choice.connector.descriptor.capabilities.kind === 'OBJECT')} />
    <Group title="File systems and network shares" onChoose={onChoose}
      choices={enabled.filter(choice => choice.connector.descriptor.capabilities.kind !== 'OBJECT')} />
    <Group title="Installed, not enabled in this project" onChoose={onChoose}
      choices={shown.filter(choice => !choice.connector.enabled)} />
    {!shown.length && <p className={cn('rounded-xl border border-dashed border-border px-4 py-6 text-center text-[13px] text-muted-foreground')}>
      {all.length ? `No storage types match “${query.trim()}”.`
        : 'No storage connectors are available. Ask an administrator to install one.'}</p>}
  </div>
}
