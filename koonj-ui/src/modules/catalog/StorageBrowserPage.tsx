import { useVirtualizer } from '@tanstack/react-virtual'
import { Fragment, useCallback, useEffect, useMemo, useRef, useState, useSyncExternalStore, type CSSProperties, type KeyboardEvent, type MouseEvent } from 'react'
import { columnVisibilityFeature, createColumnHelper, flexRender, tableFeatures, useTable, type ColumnVisibilityState } from '@tanstack/react-table'
import { ConnectionProblemBanner } from '../storage/ConnectionHealthWatcher'
import { useScanMutation } from '../../api/hooks/mutations'
import { useConnectionHealth, useActiveArchives, useCatalogSnapshot, useCatalogLocations, useTemperaturePolicy, useTransferJobs } from '../../api/hooks/queries'
import { connectorLabel, folderTree, isActiveJob, isObjectStorage, isPacked, compressionLabels, fileStateLabel, type FolderNode } from '../../api/mappers'
import type { CatalogMetadataTarget, ConnectorRef, FileMetadataDTO } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Badge, Button, Icon, bytes, count, date, storageName, temperatureTone, time } from '../../shared/ui/primitives'
import { cn } from '../../lib/utils'
import {
  DropdownMenu, DropdownMenuCheckboxItem, DropdownMenuContent, DropdownMenuItem, DropdownMenuLabel, DropdownMenuSeparator, DropdownMenuTrigger,
} from '../../components/ui/dropdown-menu'
import { Select, SelectContent, SelectItem, SelectTrigger, SelectValue } from '../../components/ui/select'
import { Tooltip } from '../../components/ui/tooltip'
import { FileInspector } from './FileInspector'
import { FavoriteButton } from './FavoriteButton'
import { favoriteKey, useCatalogFavorites } from './catalogFavorites'
import { directMetadataFor, metadataFor, metadataIndex, useCatalogMetadata } from './catalogMetadata'
import { catalogColumns, compareCatalogValues, type CatalogColumn, type CatalogSort, type SortValue } from './catalogSort'
import { fileIcon, filterEntries, stateFilters, type StateFilter } from './catalogView'
import { BulkMetadataDialog } from './MetadataForm'
import { folderTotals, indexFolderContents } from './folderContents'
import { lastActivity, temperatureOf } from './fileDates'
import { planTransfers, type TransferPlan } from './transferSelection'
import { TransferDialog, type CatalogTransferAction } from './TransferDialog'

type CatalogEntry = ({ kind: 'folder'; key: string; node: FolderNode } | { kind: 'file'; key: string; file: FileMetadataDTO }) & { depth: number }
const catalogFeatures = tableFeatures({ columnVisibilityFeature })
const catalogColumn = createColumnHelper<typeof catalogFeatures, CatalogEntry>()
const ROW_HEIGHT = 40
const columnStorageKey = 'koonj-catalog-columns'
const defaultColumns: ColumnVisibilityState = { integrity: false }
/** While the details panel is docked beside the list, the list keeps only the columns needed to scan it. */
const compactColumns: ColumnVisibilityState = { temperature: false, modified: false, integrity: false, tags: false }
const dockedQuery = '(min-width: 1280px)'

function useDockedDetails() {
  return useSyncExternalStore(change => {
    const query = window.matchMedia(dockedQuery)
    query.addEventListener('change', change)
    return () => query.removeEventListener('change', change)
  }, () => window.matchMedia(dockedQuery).matches, () => true)
}

function storedColumns(): ColumnVisibilityState {
  try {
    const stored = JSON.parse(localStorage.getItem(columnStorageKey) ?? 'null') as unknown
    return stored && typeof stored === 'object' ? stored as ColumnVisibilityState : defaultColumns
  } catch {
    return defaultColumns
  }
}

function ArchiveSpinner() {
  return <span className="catalog-archive-spinner" title="Archive in progress" role="img" aria-label="Archive in progress">
    <Icon name="retry" size={13} />
  </span>
}

function Folders({ nodes, prefix, onOpen, archiving, depth = 0 }: {
  nodes: FolderNode[]; prefix: string; onOpen: (prefix: string) => void; archiving: ReadonlySet<string>; depth?: number
}) {
  return <ul role="group" className="grid gap-px">{nodes.map(node => <FolderBranch key={node.prefix} node={node}
    prefix={prefix} onOpen={onOpen} archiving={archiving} depth={depth} />)}</ul>
}

function FolderBranch({ node, prefix, onOpen, archiving, depth }: {
  node: FolderNode; prefix: string; onOpen: (prefix: string) => void; archiving: ReadonlySet<string>; depth: number
}) {
  const [open, setOpen] = useState<boolean>()
  const expanded = open ?? prefix.startsWith(node.prefix)
  const current = node.prefix === prefix
  return <li role="treeitem" aria-expanded={node.children.length ? expanded : undefined} aria-selected={current}>
    <div className={cn('tree-row group', current && 'is-current')} style={{ paddingInlineStart: 6 + depth * 14 }}>
      {node.children.length > 0 ? <button type="button" className="tree-chevron" aria-label={(expanded ? 'Collapse ' : 'Expand ') + node.name}
        onClick={() => setOpen(!expanded)}>
        <Icon name="chevron" size={13} className={cn('transition-transform', expanded && 'rotate-90')} />
      </button> : <span className="tree-chevron" aria-hidden="true" />}
      <button type="button" className="tree-label" title={node.prefix} aria-current={current ? 'location' : undefined} onClick={() => onOpen(node.prefix)}>
        <Icon name={current || expanded ? 'folderOpen' : 'folder'} size={15} className="shrink-0 text-tone-yellow-fg" />
        <span className="truncate">{node.name}</span>
        {archiving.has(node.prefix) && <ArchiveSpinner />}
      </button>
    </div>
    {expanded && node.children.length > 0 && <Folders nodes={node.children} prefix={prefix} onOpen={onOpen} archiving={archiving} depth={depth + 1} />}
  </li>
}

function visibleFolder(nodes: FolderNode[], requested: string, parent = ''): string {
  const child = nodes.find(node => requested.startsWith(node.prefix))
  return child ? visibleFolder(child.children, requested, child.prefix) : parent
}

function storageLocationIcon(location: ConnectorRef) {
  return isObjectStorage(location) ? 'cloud' : 'drive'
}

function folderSummary(totals: { files: number; folders: number } | undefined) {
  const { files = 0, folders = 0 } = totals ?? {}
  return [files && `${count(files)} ${files === 1 ? 'file' : 'files'}`,
    folders && `${count(folders)} ${folders === 1 ? 'folder' : 'folders'}`].filter(Boolean).join(' · ') || 'Empty folder'
}

function TagsCell({ tags, failed }: { tags?: string[]; failed: boolean }) {
  if (!tags?.length) return <span role="cell" className="text-muted-foreground">{failed ? 'Unavailable' : tags ? '—' : '…'}</span>
  const shown = tags.slice(0, 2)
  return <span role="cell" className="flex min-w-0 items-center gap-1" title={tags.join(', ')}>
    <span className="sr-only">Tags: {tags.join(', ')}</span>
    <span className="flex min-w-0 items-center gap-1 overflow-hidden" aria-hidden="true">{shown.map(tag =>
      <Badge key={tag} tone="blue" className="min-w-0 shrink"><span className="truncate">{tag}</span></Badge>)}</span>
    {tags.length > shown.length && <span className="shrink-0 text-[11px] text-muted-foreground" aria-hidden="true">+{tags.length - shown.length}</span>}
  </span>
}

function isInteractive(target: EventTarget) {
  return target instanceof Element && !!target.closest('button, a, input, label, select, textarea, [role="checkbox"]')
}

export default function StorageBrowserPage({ initialConnection, initialEntry, initialPath, navigate }: {
  initialConnection: string | null; initialEntry: string | null; initialPath: string | null; navigate: (path: string) => void
}) {
  const { can } = usePermissions()
  const canTransfer = can('TRANSFER_RUN')
  const canEdit = can('CATALOG_OPERATE')
  const canScan = canEdit || can('STORAGE_MANAGE')
  const canSelect = canTransfer || canEdit
  const connections = useCatalogLocations()
  const temperaturePolicy = useTemperaturePolicy().data
  const endpoints = connections.data ?? []
  const [endpointId, setEndpointId] = useState(initialConnection)
  const [requestedFolder, setFolder] = useState<string>()
  const [sort, setSort] = useState<CatalogSort>()
  const [query, setQuery] = useState('')
  const [stateFilter, setStateFilter] = useState<StateFilter>('all')
  const [columnVisibility, setColumnVisibility] = useState<ColumnVisibilityState>(storedColumns)
  const [width, setWidth] = useState(224)
  const [fullscreen, setFullscreen] = useState(false)
  const drag = useRef<{ x: number; width: number } | null>(null)
  const [selection, setSelection] = useState<Set<string>>(() => new Set())
  const [expandedFolders, setExpandedFolders] = useState<Set<string>>(() => new Set())
  const [activeKey, setActiveKey] = useState<string>()
  const [inspectedId, setInspectedId] = useState<string>()
  const [editingSelection, setEditingSelection] = useState(false)
  const [transferRequest, setTransferRequest] = useState<{
    action: CatalogTransferAction
    plans: TransferPlan[]
    selectedItems: CatalogMetadataTarget[]
    selectedLocation: string
  }>()
  const selectedEndpoint = endpoints.find(item => item.id === endpointId) ?? endpoints[0]
  const scan = useScanMutation()
  const health = useConnectionHealth()
  const jobs = useTransferJobs(can('ACTIVITY_VIEW'))
  const scanJob = jobs.data?.find(job => job.operation === 'SCAN' && job.sourceConnectionId === selectedEndpoint?.id
    && (isActiveJob(job) || job.status === 'PAUSED'))
  const snapshot = useCatalogSnapshot(selectedEndpoint?.id, !!selectedEndpoint)
  const archives = useActiveArchives(selectedEndpoint?.id)
  const archiveIndicators = useMemo(() => {
    const folderPaths = new Set<string>()
    const filePaths = new Set<string>()
    function addFolders(path: string) {
      folderPaths.add('')
      for (let i = path.indexOf('/'); i !== -1; i = path.indexOf('/', i + 1)) folderPaths.add(path.slice(0, i + 1))
    }
    for (const archive of archives.data ?? []) {
      const currentFiles = archive.currentFiles ?? (archive.currentFile ? [archive.currentFile] : [])
      if (!currentFiles.length) archive.requestedPaths.forEach(addFolders)
      for (const currentFile of currentFiles) {
        filePaths.add(currentFile)
        addFolders(currentFile)
      }
    }
    return { folderPaths, filePaths }
  }, [archives.data])
  const annotations = useCatalogMetadata(selectedEndpoint?.id)
  const { favorites, change: changeFavorite } = useCatalogFavorites()
  const favoriteKeys = useMemo(() => new Set(favorites.data?.map(favoriteKey)), [favorites.data])
  const index = useMemo(() => metadataIndex(annotations.data ?? []), [annotations.data])
  const folders = useMemo(() => folderTree(snapshot.data?.map(file => file.entryType === 'DIRECTORY' ? file.relativePath.replace(/\/+$/, '') + '/' : file.relativePath) ?? []), [snapshot.data])
  const initialLocation = initialPath ?? (initialEntry && requestedFolder === undefined
    ? snapshot.data?.find(file => file.id === initialEntry)?.relativePath : undefined) ?? ''
  const requestedPath = requestedFolder ?? initialLocation.slice(0, initialLocation.lastIndexOf('/') + 1)
  const folder = snapshot.data ? visibleFolder(folders, requestedPath) : requestedPath
  const locationName = folder.split('/').filter(Boolean).at(-1) ?? selectedEndpoint?.name ?? ''
  const totalsByFolder = useMemo(() => folderTotals(folders, snapshot.data ?? []), [folders, snapshot.data])
  const locationTotals = totalsByFolder.get(folder)
  const catalog = useMemo(() => indexFolderContents(folders, snapshot.data ?? []), [folders, snapshot.data])
  const files = useMemo(() => snapshot.data ?? [], [snapshot.data])
  const filtering = !!query.trim() || stateFilter !== 'all'
  const orderContents = useMemo(() => (prefix: string) => {
    const contents = catalog.contents(prefix)
    const entries = filterEntries([
      ...contents.folders.map(node => ({ kind: 'folder' as const, key: node.prefix, node })),
      ...contents.files.map(file => ({ kind: 'file' as const, key: file.id, file })),
    ], query, stateFilter)
    if (!sort) return entries
    const { column, direction } = sort

    function sortValue(entry: typeof entries[number]): SortValue {
      const file = entry.kind === 'file' ? entry.file : undefined
      switch (column) {
        case 'name': return entry.kind === 'folder' ? entry.node.name : entry.file.fileName
        case 'size': return entry.kind === 'folder' ? totalsByFolder.get(entry.node.prefix)?.sizeBytes : file && (file.entryType === 'SYMLINK' ? 0 : file.sizeBytes)
        case 'state': return file ? fileStateLabel(file) : undefined
        case 'temperature': {
          const temperature = temperatureOf(lastActivity(file), temperaturePolicy)
          return temperature ? { COLD: 0, WARM: 1, HOT: 2 }[temperature] : undefined
        }
        case 'modified': return file?.lastModifiedAt ? Date.parse(file.lastModifiedAt) : undefined
        case 'integrity': return file ? Number(!!file.checksumSha256) : undefined
        case 'tags': {
          const target: CatalogMetadataTarget = entry.kind === 'folder' ? { scope: 'FOLDER', path: entry.node.prefix }
            : { scope: 'FILE', path: entry.file.relativePath }
          return directMetadataFor(index, target).tags.join(' ') || undefined
        }
      }
    }

    return entries.map(entry => ({ entry, value: sortValue(entry) }))
      .sort((left, right) => compareCatalogValues(left.value, right.value, direction))
      .map(({ entry }) => entry)
  }, [catalog, index, sort, totalsByFolder, temperaturePolicy, query, stateFilter])
  const ordered = useMemo(() => orderContents(folder), [orderContents, folder])
  const folderEntryCount = useMemo(() => {
    const contents = catalog.contents(folder)
    return contents.folders.length + contents.files.length
  }, [catalog, folder])
  const total = ordered.length
  const visible = useMemo(() => {
    const rows: CatalogEntry[] = []
    function append(entries: typeof ordered, depth: number) {
      for (const entry of entries) {
        rows.push({ ...entry, depth })
        if (entry.kind === 'folder' && expandedFolders.has(entry.key)) append(orderContents(entry.key), depth + 1)
      }
    }
    append(ordered, 0)
    return rows
  }, [ordered, orderContents, expandedFolders])
  const initialIndex = useMemo(() => requestedFolder === undefined && (initialEntry || initialPath)
    ? visible.findIndex(entry => entry.key === initialEntry || (!initialEntry && entry.kind === 'file' && entry.file.relativePath === initialPath))
    : -1, [requestedFolder, initialEntry, initialPath, visible])
  const locatedKey = visible[initialIndex]?.key
  const segments = folder.split('/').filter(Boolean)
  const wholeFolderSelected = selection.has(folder)
  const [selected, selectedFolders] = useMemo(() => {
    const selectedFiles = []
    const selectedFolders = []
    if (wholeFolderSelected) selectedFolders.push({ prefix: folder, name: locationName, children: [] })
    if (selection.size) {
      for (const entry of visible) {
        if (!selection.has(entry.key)) continue
        if (entry.kind === 'folder') selectedFolders.push(entry.node)
        else selectedFiles.push(entry.file)
      }
    }
    return [selectedFiles, selectedFolders] as const
  }, [visible, selection, wholeFolderSelected, folder, locationName])
  const selectedTargets: CatalogMetadataTarget[] = [...selected.map(file => ({ scope: 'FILE' as const, path: file.relativePath })),
    ...selectedFolders.map(node => ({ scope: 'FOLDER' as const, path: node.prefix }))]
  const inspectedFolder = inspectedId ? catalog.foldersByPath.get(inspectedId) : undefined
  const inspected = inspectedId && !inspectedFolder
    ? files.find(file => file.entryType !== 'DIRECTORY' && file.id === inspectedId) : undefined
  const inspectedTarget: CatalogMetadataTarget | undefined = inspected ? { scope: 'FILE', path: inspected.relativePath }
    : inspectedFolder ? { scope: 'FOLDER', path: inspectedFolder.prefix } : undefined
  const plans = useMemo(() => planTransfers(selectedEndpoint, endpoints, selected, selectedFolders, files),
    [selectedEndpoint, endpoints, selected, selectedFolders, files])
  const inspectorPlans = useMemo(() => planTransfers(selectedEndpoint, endpoints, inspected ? [inspected] : [],
    inspectedFolder ? [inspectedFolder] : [], files), [selectedEndpoint, endpoints, inspected, inspectedFolder, files])
  const archivePlan = plans.archive
  const inspectorArchivePlan = inspectorPlans.archive
  const visibleKeys = useMemo(() => ordered.map(entry => entry.key), [ordered])
  const someVisibleSelected = filtering ? visibleKeys.some(key => selection.has(key)) : selection.size > 0
  const allVisibleSelected = filtering ? visibleKeys.length > 0 && visibleKeys.every(key => selection.has(key)) : wholeFolderSelected

  function favoriteButton(target: CatalogMetadataTarget, name: string) {
    if (!selectedEndpoint) return null
    const item = { ...target, connectionId: selectedEndpoint.id }
    const favorited = favoriteKeys.has(favoriteKey(item))
    return <FavoriteButton name={name} favorited={favorited} disabled={!favorites.data || changeFavorite.isPending}
      onClick={() => changeFavorite.mutate({ ...item, favorite: !favorited })} />
  }

  function toggle(key: string, checked: boolean) {
    setSelection(previous => {
      const next = new Set(previous)
      if (checked) next.add(key)
      else next.delete(key)
      return next
    })
  }

  function toggleAll(checked: boolean) {
    if (!filtering) {
      setSelection(checked ? new Set([folder]) : new Set())
      return
    }
    setSelection(previous => {
      const next = new Set(previous)
      for (const key of visibleKeys) {
        if (checked) next.add(key)
        else next.delete(key)
      }
      return next
    })
  }

  function startTransfer(action: CatalogTransferAction, plans: TransferPlan[], selectedItems: CatalogMetadataTarget[]) {
    if (!plans.length || !selectedEndpoint) return
    setInspectedId(undefined)
    setTransferRequest({ action, plans, selectedItems, selectedLocation: selectedEndpoint.name })
  }

  function toggleFolder(prefix: string) {
    const next = new Set(expandedFolders)
    if (next.delete(prefix)) {
      setSelection(previous => {
        const selected = new Set(previous)
        for (const entry of visible) {
          const path = entry.kind === 'folder' ? entry.node.prefix : entry.file.relativePath
          if (path !== prefix && path.startsWith(prefix)) selected.delete(entry.key)
        }
        return selected
      })
    } else next.add(prefix)
    setExpandedFolders(next)
  }

  const viewport = useRef<HTMLDivElement>(null)
  const getItemKey = useCallback((index: number) => visible[index].key, [visible])
  const virtual = useVirtualizer({ count: visible.length, getScrollElement: () => viewport.current, estimateSize: () => ROW_HEIGHT,
    getItemKey, overscan: 12 })
  const targetOf = (entry: CatalogEntry): CatalogMetadataTarget => entry.kind === 'folder'
    ? { scope: 'FOLDER', path: entry.node.prefix } : { scope: 'FILE', path: entry.file.relativePath }
  const inspectKey = (entry: CatalogEntry) => entry.kind === 'folder' ? entry.node.prefix : entry.file.id
  const sortHeader = (column: CatalogColumn, align?: 'end') => {
    const direction = sort?.column === column ? sort.direction : undefined
    return <button type="button" className={cn('catalog-sort', align === 'end' && 'ml-auto flex-row-reverse')} onClick={() => sortBy(column)}>
      {catalogColumns[column]}
      <Icon name={direction === 'ascending' ? 'up' : direction === 'descending' ? 'sortDown' : 'sort'} size={12}
        className={direction ? 'opacity-100' : 'opacity-0 transition-opacity group-hover/header:opacity-60'} />
    </button>
  }
  const columns = catalogColumn.columns([
    catalogColumn.display({ id: 'select', enableHiding: false, meta: { width: '36px' }, header: () => <input type="checkbox"
      aria-label={filtering ? 'Select all matching items' : 'Select all files and folders in this location'}
      title={filtering ? 'Select all matching items in this folder' : 'Select all items, including subfolders'}
      ref={input => { if (input) input.indeterminate = !allVisibleSelected && someVisibleSelected }}
      disabled={!canSelect || !total} checked={canSelect && allVisibleSelected}
      onChange={event => toggleAll(event.target.checked)} />,
    cell: ({ row: { original: entry } }) => <span role="cell" className="flex justify-center"><input type="checkbox"
      aria-label={entry.kind === 'folder' ? 'Select folder ' + entry.node.name : 'Select ' + entry.file.fileName}
      disabled={!canSelect || wholeFolderSelected} checked={canSelect && (wholeFolderSelected || selection.has(entry.key))}
      onChange={event => toggle(entry.key, event.target.checked)} /></span> }),
    catalogColumn.display({ id: 'name', enableHiding: false, meta: { width: 'minmax(200px, 1fr)', label: 'Name' }, header: () => sortHeader('name'),
      cell: ({ row: { original: entry } }) => {
        const indent = { paddingInlineStart: Math.min(entry.depth, 6) * 18 }
        if (entry.kind === 'folder') {
          const { node } = entry
          const totals = totalsByFolder.get(node.prefix)
          const expandable = Boolean(totals && (totals.files || totals.folders))
          const expanded = expandedFolders.has(node.prefix)
          return <span role="cell" className="flex min-w-0 items-center gap-1" style={indent}>
            {expandable ? <button type="button" className="catalog-disclosure" aria-expanded={expanded}
              aria-label={(expanded ? 'Collapse ' : 'Expand ') + node.name} onClick={() => toggleFolder(node.prefix)}>
              <Icon name="chevron" size={14} className={cn('transition-transform', expanded && 'rotate-90')} />
            </button> : <span className="catalog-disclosure" aria-hidden="true" />}
            <button type="button" className="catalog-entry-link" title={`Open ${node.prefix}`} onClick={() => openFolder(node.prefix)}>
              <Icon name="folder" size={16} className="shrink-0 fill-tone-yellow-bg text-tone-yellow-fg" />
              <span className="truncate font-medium">{node.name}</span>
            </button>
            <span className="hidden shrink-0 truncate text-xs text-muted-foreground sm:inline">{folderSummary(totals)}</span>
            {archiveIndicators.folderPaths.has(node.prefix) && <ArchiveSpinner />}
          </span>
        }
        const { file } = entry
        const symlink = file.entryType === 'SYMLINK'
        return <span role="cell" className="flex min-w-0 items-center gap-1" style={indent}>
          <span className="catalog-disclosure" aria-hidden="true" />
          <span className="flex min-w-0 items-center gap-2 px-1" title={file.relativePath}>
            <Icon name={fileIcon(file)} size={16} className="shrink-0 text-muted-foreground" />
            <span className="truncate">{file.fileName}</span>
          </span>
          {symlink && <Badge tone="blue" className="shrink-0">Symlink</Badge>}
          {isPacked(file) && <Badge className="shrink-0">{compressionLabels[file.compression]}</Badge>}
          {archiveIndicators.filePaths.has(file.relativePath) && <ArchiveSpinner />}
        </span>
      } }),
    catalogColumn.display({ id: 'size', meta: { width: '84px', label: catalogColumns.size }, header: () => sortHeader('size', 'end'),
      cell: ({ row: { original: entry } }) => <span role="cell" className="text-right text-muted-foreground tabular-nums">{entry.kind === 'folder'
        ? bytes(totalsByFolder.get(entry.node.prefix)?.sizeBytes ?? 0) : entry.file.entryType === 'SYMLINK' ? '0B' : bytes(entry.file.sizeBytes)}</span> }),
    catalogColumn.display({ id: 'state', meta: { width: '168px', label: catalogColumns.state }, header: () => sortHeader('state'), cell: ({ row: { original: entry } }) => {
      if (entry.kind === 'folder') return <span role="cell" className="text-muted-foreground">—</span>
      const { file } = entry
      const archived = file.storageState === 'ARCHIVED'
      const stateLabel = fileStateLabel(file)
      const storageClass = file.s3StorageClass
      const label = archived && storageClass ? stateLabel + ' · ' + (storageName[storageClass] ?? storageClass) : stateLabel
      return <span role="cell" className="catalog-file-state min-w-0" title={label}>
        <Badge dot tone={archived || file.storageState === 'ARCHIVED_COPY' ? 'green' : file.storageState === 'FAILED' ? 'red' : 'neutral'}>
          <span>{label}</span>
        </Badge>
      </span>
    } }),
    catalogColumn.display({ id: 'temperature', meta: { width: '84px', label: catalogColumns.temperature }, header: () => sortHeader('temperature'),
      cell: ({ row: { original: entry } }) => {
        const temperature = entry.kind === 'file' ? temperatureOf(lastActivity(entry.file), temperaturePolicy) : undefined
        return <span role="cell" className="text-muted-foreground">{temperature ? <Badge tone={temperatureTone[temperature]}>{temperature}</Badge> : '—'}</span>
      } }),
    catalogColumn.display({ id: 'modified', meta: { width: '104px', label: catalogColumns.modified }, header: () => sortHeader('modified'),
      cell: ({ row: { original: entry } }) => {
        const modified = entry.kind === 'file' ? entry.file.lastModifiedAt : undefined
        return <span role="cell" className="truncate text-muted-foreground tabular-nums">{modified
          ? <time dateTime={modified} title={`${date(modified)} · ${time(modified)}`}>{date(modified)}</time> : '—'}</span>
      } }),
    catalogColumn.display({ id: 'integrity', meta: { width: '88px', label: catalogColumns.integrity }, header: () => sortHeader('integrity'),
      cell: ({ row: { original: entry } }) =>
        <span role="cell" className="text-muted-foreground">{entry.kind === 'file' && entry.file.checksumSha256 ? <Badge tone="green">Recorded</Badge> : '—'}</span> }),
    catalogColumn.display({ id: 'tags', meta: { width: 'minmax(100px, 0.5fr)', label: catalogColumns.tags }, header: () => sortHeader('tags'),
      cell: ({ row: { original: entry } }) =>
        <TagsCell tags={annotations.data ? directMetadataFor(index, targetOf(entry)).tags : undefined} failed={annotations.isError} /> }),
    catalogColumn.display({ id: 'actions', enableHiding: false, meta: { width: '64px' }, header: () => <span className="sr-only">Favorite and details</span>,
      cell: ({ row: { original: entry } }) => {
        const name = entry.kind === 'folder' ? entry.node.name : entry.file.fileName
        const key = inspectKey(entry)
        return <span role="cell" className="catalog-row-actions">
          {favoriteButton(targetOf(entry), name)}
          <Button icon="details" variant="quiet" className="icon-button catalog-info-button" title="Show details"
            aria-label={`Show details for ${name}`} aria-expanded={inspectedId === key} onClick={() => openDetails(entry)} />
        </span>
      } }),
  ])
  const docked = useDockedDetails()
  const compact = docked && !!inspectedId
  const table = useTable({ features: catalogFeatures, columns, data: visible, getRowId: entry => entry.key,
    state: { columnVisibility: compact ? { ...columnVisibility, ...compactColumns } : columnVisibility },
    onColumnVisibilityChange: setColumnVisibility })
  const tableRows = table.getRowModel().rows
  const visibleColumns = table.getVisibleLeafColumns()
  const gridTemplateColumns = visibleColumns.map(column => column.columnDef.meta?.width ?? 'auto').join(' ')
  const gridMinWidth = visibleColumns.reduce((sum, column) => sum + 10 + Number(/(\d+)px/.exec(column.columnDef.meta?.width ?? '')?.[1] ?? 80), 12)
  const hideableColumns = table.getAllLeafColumns().filter(column => column.columnDef.enableHiding !== false)

  useEffect(() => { localStorage.setItem(columnStorageKey, JSON.stringify(columnVisibility)) }, [columnVisibility])
  const located = useRef(false)
  useEffect(() => {
    if (initialIndex < 0 || located.current) return
    located.current = true
    setActiveKey(visible[initialIndex].key)
    virtual.scrollToIndex(initialIndex, { align: 'center' })
  }, [initialIndex, visible, virtual])

  function resetView(preserveFolder = true) {
    if (!preserveFolder || !wholeFolderSelected) setSelection(new Set())
    setExpandedFolders(new Set())
    setActiveKey(undefined)
    if (viewport.current) viewport.current.scrollTop = 0
  }

  function openFolder(prefix: string) {
    setFolder(prefix)
    setQuery('')
    setStateFilter('all')
    resetView(false)
    setInspectedId(undefined)
    if (viewport.current) viewport.current.scrollLeft = 0
  }

  function openDetails(entry: CatalogEntry) {
    setActiveKey(entry.key)
    setInspectedId(inspectKey(entry))
  }

  function sortBy(column: CatalogColumn) {
    setSort(previous => ({ column, direction: previous?.column === column && previous.direction === 'ascending'
      ? 'descending' : 'ascending' }))
    resetView()
  }

  function filterBy(next: { query?: string; state?: StateFilter }) {
    if (next.query !== undefined) setQuery(next.query)
    if (next.state !== undefined) setStateFilter(next.state)
    setSelection(new Set())
    setExpandedFolders(new Set())
    setActiveKey(undefined)
    if (viewport.current) viewport.current.scrollTop = 0
  }

  function moveActive(offset: number) {
    if (!visible.length) return
    const current = visible.findIndex(entry => entry.key === activeKey)
    const next = Math.max(0, Math.min(visible.length - 1, current < 0 ? (offset > 0 ? 0 : visible.length - 1) : current + offset))
    const entry = visible[next]
    setActiveKey(entry.key)
    if (inspectedId) setInspectedId(inspectKey(entry))
    virtual.scrollToIndex(next, { align: 'auto' })
  }

  function onListKeyDown(event: KeyboardEvent<HTMLDivElement>) {
    if (event.target instanceof HTMLInputElement || event.target instanceof HTMLTextAreaElement) return
    const active = visible.find(entry => entry.key === activeKey)
    const pageRows = Math.max(1, Math.floor((viewport.current?.clientHeight ?? 400) / ROW_HEIGHT) - 2)
    const keys: Record<string, () => void> = {
      ArrowDown: () => moveActive(1),
      ArrowUp: () => moveActive(-1),
      PageDown: () => moveActive(pageRows),
      PageUp: () => moveActive(-pageRows),
      Home: () => moveActive(-visible.length),
      End: () => moveActive(visible.length),
      ArrowRight: () => { if (active?.kind === 'folder' && !expandedFolders.has(active.key)) toggleFolder(active.key) },
      ArrowLeft: () => { if (active?.kind === 'folder' && expandedFolders.has(active.key)) toggleFolder(active.key) },
      Enter: () => { if (active) active.kind === 'folder' ? openFolder(active.node.prefix) : openDetails(active) },
      ' ': () => { if (active && canSelect && !wholeFolderSelected) toggle(active.key, !selection.has(active.key)) },
      Backspace: () => { if (folder) openFolder(segments.slice(0, -1).map(segment => segment + '/').join('')) },
      Escape: () => {
        if (inspectedId) setInspectedId(undefined)
        else if (selection.size) setSelection(new Set())
        else setFullscreen(false)
      },
    }
    if (event.target !== event.currentTarget && (event.key === 'Enter' || event.key === ' ')) return
    const action = keys[event.key]
    if (!action || event.metaKey || event.ctrlKey || event.altKey) return
    event.preventDefault()
    action()
  }

  function onRowClick(event: MouseEvent<HTMLDivElement>, entry: CatalogEntry) {
    if (isInteractive(event.target)) {
      setActiveKey(entry.key)
      return
    }
    openDetails(entry)
    viewport.current?.focus({ preventScroll: true })
  }

  const resize = (size: number) => setWidth(Math.min(380, Math.max(200, size)))

  const failed = connections.isError ? connections : snapshot.isError ? snapshot : undefined
  if (failed?.error && !transferRequest) return <ApiPageState loadingLabel="Loading catalog" error={failed.error}
    retry={() => void failed.refetch()} retrying={failed.isFetching} />
  if (connections.isPending || (selectedEndpoint && snapshot.isPending && !transferRequest)) {
    return <ApiPageState loadingLabel="Loading catalog" />
  }

  const details = selectedEndpoint && inspectedTarget ? <FileInspector variant="panel" key={inspectedId} file={inspected} target={inspectedTarget}
    favoriteControl={favoriteButton(inspectedTarget, inspected?.fileName ?? inspectedFolder?.name ?? inspectedTarget.path)}
    folderDetails={inspectedFolder ? folderSummary(totalsByFolder.get(inspectedFolder.prefix)) : undefined}
    location={selectedEndpoint} connections={endpoints} navigate={navigate} temperaturePolicy={temperaturePolicy}
    metadata={annotations.data ? metadataFor(index, inspectedTarget) : undefined}
    metadataError={annotations.error} onRetry={() => void annotations.refetch()} writable={canEdit}
    onClose={() => { setInspectedId(undefined); viewport.current?.focus({ preventScroll: true }) }}
    onOpen={inspectedFolder && inspectedFolder.prefix !== folder ? () => openFolder(inspectedFolder.prefix) : undefined}
    onArchive={canTransfer && inspectorArchivePlan ? () => startTransfer('archive', [inspectorArchivePlan], [inspectedTarget]) : undefined}
    onRecall={canTransfer && inspectorPlans.recall.length > 0 ? () => startTransfer('recall', inspectorPlans.recall, [inspectedTarget]) : undefined} />
    : undefined

  return <div className={fullscreen ? 'explorer-fullscreen' : 'catalog-page'} onKeyDown={event => {
    if (event.key === 'Escape' && fullscreen && !event.defaultPrevented && !event.currentTarget.querySelector('dialog[open]')) setFullscreen(false)
  }}>
    <div className="page-heading"><div><h1>Catalog</h1><p>Browse, inspect and move files across storage locations.</p></div>
      <Button icon={fullscreen ? 'minimize' : 'maximize'} aria-pressed={fullscreen} onClick={() => setFullscreen(!fullscreen)}>
        {fullscreen ? 'Exit full screen' : 'Full screen'}
      </Button>
    </div>
    {!selectedEndpoint
      ? <p className="panel empty">Add a storage connection to browse its catalog.</p>
      : <div className={cn('catalog-explorer', details && 'has-details')} style={{ '--tree-width': `${width}px` } as CSSProperties}>
        <aside className="catalog-locations" aria-label="Storage locations">
          {[false, true].map(cloud => {
            const locations = endpoints.filter(item => isObjectStorage(item) === cloud)
            return locations.length > 0 && <section key={String(cloud)}>
              <h2 className="catalog-locations-label">{cloud ? 'Object storage' : 'On-premise storage'}</h2>
              <ul className="grid gap-px">{locations.map(item => {
                const current = item.id === selectedEndpoint.id
                return <li key={item.id}>
                  <div className={cn('tree-row', current && !folder && 'is-current')}>
                    <button type="button" className="tree-label pl-2" aria-current={current && !folder ? 'location' : undefined}
                      onClick={() => { setEndpointId(item.id); openFolder('') }}>
                      <Icon name={storageLocationIcon(item)} size={15} className="shrink-0 text-muted-foreground" />
                      <span className={cn('truncate', current && 'font-medium')}>{item.name}</span>
                      <small className="ml-auto shrink-0 rounded px-1 text-[10px] font-medium text-muted-foreground ring-1 ring-border">{connectorLabel(item)}</small>
                    </button>
                  </div>
                  {current && folders.length > 0 && <div role="tree" aria-label={`${item.name} folders`} className="mt-px">
                    <Folders nodes={folders} prefix={folder} onOpen={openFolder} archiving={archiveIndicators.folderPaths} depth={1} />
                  </div>}
                </li>
              })}</ul>
            </section>
          })}
        </aside>
        <div className="tree-resizer" role="separator" aria-label="Resize storage locations" aria-orientation="vertical"
          aria-valuemin={200} aria-valuemax={380} aria-valuenow={width} tabIndex={0}
          onPointerDown={event => { drag.current = { x: event.clientX, width }; event.currentTarget.setPointerCapture(event.pointerId) }}
          onPointerMove={event => { if (drag.current) resize(drag.current.width + event.clientX - drag.current.x) }}
          onLostPointerCapture={() => { drag.current = null }}
          onKeyDown={event => {
            if (event.key !== 'ArrowLeft' && event.key !== 'ArrowRight') return
            event.preventDefault()
            resize(width + (event.key === 'ArrowLeft' ? -12 : 12))
          }} />
        <section className="catalog-main" aria-label="Catalog contents">
          <ConnectionProblemBanner status={health.data?.find(status => status.connectionId === selectedEndpoint.id)} navigate={navigate} />
          <header className="catalog-toolbar">
            <div className="flex min-w-0 items-center gap-2">
              <Tooltip content="Up one folder" side="bottom" disabled={!folder}>
                <Button icon="parent" variant="quiet" className="icon-button" aria-label="Up one folder" disabled={!folder}
                  onClick={() => openFolder(segments.slice(0, -1).map(segment => segment + '/').join(''))} />
              </Tooltip>
              <nav className="catalog-breadcrumbs" aria-label="Catalog path">
                <ol>
                  <li><button type="button" aria-current={!folder ? 'location' : undefined} onClick={() => openFolder('')}>
                    <Icon name={storageLocationIcon(selectedEndpoint)} size={14} />{selectedEndpoint.name}
                  </button></li>
                  {segments.length > 3 && <li aria-hidden="true"><Icon name="chevron" size={12} /><span className="px-1">…</span></li>}
                  {segments.map((segment, index) => {
                    if (segments.length > 3 && index < segments.length - 2) return null
                    const prefix = segments.slice(0, index + 1).join('/') + '/'
                    return <li key={prefix}><Icon name="chevron" size={12} />
                      <button type="button" title={prefix} aria-current={prefix === folder ? 'location' : undefined} onClick={() => openFolder(prefix)}>
                        <span className="max-w-[24ch] truncate">{segment}</span>
                      </button>
                    </li>
                  })}
                </ol>
              </nav>
              {archiveIndicators.folderPaths.has(folder) && <ArchiveSpinner />}
              <div className="ml-auto flex shrink-0 items-center gap-1.5">
                {canScan && <Button icon="scan" size="sm" disabled={!selectedEndpoint.active || scan.isPending || !!scanJob}
                  onClick={() => scan.mutate(selectedEndpoint.id)}>{scanJob?.status === 'PAUSED' ? 'Scan paused' : scanJob ? 'Scanning…' : 'Scan'}</Button>}
                {folder && <Button icon="details" size="sm" aria-expanded={inspectedId === folder}
                  onClick={() => { setActiveKey(undefined); setInspectedId(inspectedId === folder ? undefined : folder) }}>Folder details</Button>}
              </div>
            </div>
            <div className="flex flex-wrap items-center gap-2">
              <label className="catalog-filter">
                <Icon name="search" size={14} className="text-muted-foreground" />
                <span className="sr-only">Filter this folder by name</span>
                <input type="search" value={query} placeholder={`Filter ${count(folderEntryCount)} ${folderEntryCount === 1 ? 'item' : 'items'} by name`}
                  onChange={event => filterBy({ query: event.target.value })}
                  onKeyDown={event => {
                    if (event.key === 'Escape' && query) { event.preventDefault(); filterBy({ query: '' }) }
                    if (event.key === 'ArrowDown') { event.preventDefault(); viewport.current?.focus(); moveActive(1) }
                  }} />
              </label>
              <Select value={stateFilter} onValueChange={value => filterBy({ state: value as StateFilter })}>
                <SelectTrigger aria-label="Show storage state" className="h-8 w-[150px] text-[13px]">
                  <span className="flex min-w-0 items-center gap-1.5"><Icon name="filter" size={13} className="text-muted-foreground" /><SelectValue /></span>
                </SelectTrigger>
                <SelectContent>
                  {Object.entries(stateFilters).map(([id, option]) => <SelectItem key={id} value={id}>{option.label}</SelectItem>)}
                </SelectContent>
              </Select>
              <DropdownMenu>
                <DropdownMenuTrigger asChild>
                  <Button icon="columns" size="sm" aria-label="Choose columns" disabled={compact}
                    title={compact ? 'Close the details panel to choose columns' : undefined}>Columns</Button>
                </DropdownMenuTrigger>
                <DropdownMenuContent align="end" className="w-48">
                  <DropdownMenuLabel>Visible columns</DropdownMenuLabel>
                  {hideableColumns.map(column => <DropdownMenuCheckboxItem key={column.id} checked={column.getIsVisible()}
                    onSelect={event => event.preventDefault()} onCheckedChange={value => column.toggleVisibility(!!value)}>
                    {column.columnDef.meta?.label ?? column.id}
                  </DropdownMenuCheckboxItem>)}
                  <DropdownMenuSeparator />
                  <DropdownMenuItem onSelect={() => setColumnVisibility(defaultColumns)}><Icon name="retry" size={14} />Reset to default</DropdownMenuItem>
                </DropdownMenuContent>
              </DropdownMenu>
              {locationTotals && <dl className="catalog-totals" aria-label="Catalog totals including subfolders">
                <div><dt className="sr-only">Total size</dt><dd>{bytes(locationTotals.sizeBytes)}</dd></div>
                <div><dt>Files</dt><dd>{count(locationTotals.files)}</dd></div>
                <div><dt>Folders</dt><dd>{count(locationTotals.folders)}</dd></div>
              </dl>}
            </div>
          </header>
          <div className="catalog-viewport" ref={viewport} tabIndex={0} role="region" aria-label="Scrollable catalog table"
            aria-describedby="catalog-keyboard-hint" onKeyDown={onListKeyDown}>
            <div className="catalog-grid" role="table" aria-label="Catalog folders and files" aria-rowcount={visible.length + 1}
              style={{ '--catalog-columns': gridTemplateColumns, minWidth: gridMinWidth } as CSSProperties}>
              {table.getHeaderGroups().map(group => <div className="catalog-row catalog-header group/header" role="row" aria-rowindex={1} key={group.id}>
                {group.headers.map(header => {
                  const sortable = header.column.id in catalogColumns
                  const direction = sortable && sort?.column === header.column.id ? sort.direction : undefined
                  return <span role="columnheader" key={header.id} aria-sort={direction} className={cn('flex min-w-0 items-center',
                    header.column.id === 'select' && 'justify-center', header.column.id === 'size' && 'justify-end')}>
                    {flexRender(header.column.columnDef.header, header.getContext())}
                  </span>
                })}
              </div>)}
              <div className="relative" role="rowgroup" style={{ height: virtual.getTotalSize() }}>
                {virtual.getVirtualItems().map(item => {
                  const row = tableRows[item.index]
                  if (!row) return null
                  const entry = row.original
                  const checked = canSelect && (wholeFolderSelected || selection.has(entry.key))
                  return <div className="catalog-row catalog-body-row" role="row" aria-rowindex={item.index + 2} key={row.id}
                    data-active={entry.key === activeKey || undefined} data-checked={checked || undefined}
                    data-located={entry.key === locatedKey || undefined} data-inspected={inspectedId === inspectKey(entry) || undefined}
                    style={{ transform: `translateY(${item.start}px)`, height: item.size }}
                    onClick={event => onRowClick(event, entry)}
                    onDoubleClick={event => { if (entry.kind === 'folder' && !isInteractive(event.target)) openFolder(entry.node.prefix) }}>
                    {row.getVisibleCells().map(cell => <Fragment key={cell.id}>{flexRender(cell.column.columnDef.cell, cell.getContext())}</Fragment>)}
                  </div>
                })}
              </div>
            </div>
            {total === 0 && <div className="catalog-empty">
              <span className="grid size-10 place-items-center rounded-full bg-subtle text-muted-foreground"><Icon name={filtering ? 'search' : 'folder'} size={18} /></span>
              <strong>{filtering ? 'No items match these filters' : 'This folder is empty'}</strong>
              {filtering && <Button size="sm" onClick={() => filterBy({ query: '', state: 'all' })}>Clear filters</Button>}
            </div>}
          </div>
          <footer className="catalog-status">
            <span aria-live="polite" className="truncate">{count(total)} {total === 1 ? 'item' : 'items'}{filtering && ` of ${count(folderEntryCount)}`}
              {visible.length > total && ` · ${count(visible.length - total)} in expanded folders`}</span>
            <span id="catalog-keyboard-hint" className={cn('hidden items-center gap-1.5 whitespace-nowrap', !inspectedId && 'lg:flex')}>
              <Icon name="keyboard" size={13} />
              <kbd>↑</kbd><kbd>↓</kbd> move · <kbd>Enter</kbd> open · <kbd>Space</kbd> select · <kbd>⌫</kbd> up a folder
            </span>
          </footer>
        </section>
        {details}
      </div>}
    {canSelect && selectedTargets.length > 0 && <div className="bulk-bar" aria-label="Selection actions">
      <strong>{wholeFolderSelected ? 'All files and folders selected' : `${count(selectedTargets.length)} selected`}</strong>
      <Button icon="close" aria-label="Clear selection" onClick={() => setSelection(new Set())} />
      {canEdit && (!wholeFolderSelected || folder) && <Button variant="primary" icon="layers" onClick={() => setEditingSelection(true)}>Edit metadata</Button>}
      {canTransfer && archivePlan && <Button icon="upload" onClick={() => startTransfer('archive', [archivePlan], selectedTargets)}>Archive to S3</Button>}
      {canTransfer && plans.recall.length > 0 && <Button icon="download" onClick={() => startTransfer('recall', plans.recall, selectedTargets)}>Recall to Source</Button>}
      {canTransfer && !archivePlan && !plans.recall.length && <span>No eligible files for archive or recall</span>}
    </div>}
    {canEdit && selectedEndpoint && editingSelection && selectedTargets.length > 0 &&
      <BulkMetadataDialog connectionId={selectedEndpoint.id} targets={selectedTargets} onClose={() => setEditingSelection(false)}
        onSaved={() => { setEditingSelection(false); setSelection(new Set()) }} />}
    {canTransfer && transferRequest && <TransferDialog action={transferRequest.action} plans={transferRequest.plans}
      selectedItems={transferRequest.selectedItems} selectedLocation={transferRequest.selectedLocation} locations={endpoints}
      onClose={() => setTransferRequest(undefined)} onSubmitted={() => {
        setSelection(new Set())
        setTransferRequest(undefined)
      }} />}
  </div>
}
