import { useRef, useState } from 'react'
import { useMutation } from '@tanstack/react-query'
import { createColumnHelper, tableFeatures, useTable } from '@tanstack/react-table'
import { useAccessTimes, useCatalogLocations, useInsightFiles, useInsightFolders, useInsightsHeatmap, useInsightsSummary, useInsightsTrend } from '../../api/hooks/queries'
import { isObjectStorage } from '../../api/mappers'
import { insightsService } from '../../api/services/insightsService'
import type { CatalogLocationDTO, FileActivity, FileMetadataDTO, InsightFolderDTO, InsightsSummaryDTO } from '../../api/types'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { DataTable } from '../../components/ui/data-table'
import { Select, SelectContent, SelectItem, SelectSeparator, SelectTrigger, SelectValue } from '../../components/ui/select'
import { cn } from '../../lib/utils'
import { saveFile } from '../../shared/download'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { LoadingRows, type Navigate } from '../../shared/ui/feedback'
import { Card, EmptyState, PageHeader, StatStrip, linkHandler, toneSoft } from '../../shared/ui/layout'
import { Badge, Button, Icon, bytes, count, date, percent } from '../../shared/ui/primitives'
import { fileIcon } from '../catalog/catalogView'
import { currency, monthlySavings, savingsRate } from '../storage/storageUsage'
import { ArchiveDialog } from './ArchiveDialog'
import { HeatLegend, Heatmap } from './Heatmap'
import { TrendChart } from './TrendChart'
import { accessWarning, ageLabel, basisChoices, categories, fileParams, folderTrail, isArchivable, isSelected, readView, rowChoices, sizeLabels, staleChoices, staleWord, trendChange, viewHref, type InsightsView } from './insightsView'

const all = 'all'
const pageSize = 25
const features = tableFeatures({})
const column = createColumnHelper<typeof features, FileMetadataDTO>()
const noFiles: FileMetadataDTO[] = []
const filesLabel = (value: number) => `${count(value)} ${value === 1 ? 'file' : 'files'}`

const filterLabels = ({ staleDays, selection }: InsightsView, locations: CatalogLocationDTO[]) => [
  selection?.category && categories[selection.category].label, selection?.size && sizeLabels[selection.size],
  selection?.location && locations.find(location => location.id === selection.location)?.name,
  ageLabel(selection?.minAgeDays ?? staleDays, selection?.maxAgeDays)].filter(Boolean)

function Choices<T extends string>({ label, options, value, onChange }: {
  label: string; options: Record<T, string>; value: T; onChange: (value: T) => void
}) {
  return <div role="group" aria-label={label} className="flex gap-0.5 rounded-md border border-border bg-surface-muted p-0.5">
    {(Object.entries(options) as [T, string][]).map(([id, text]) => <button key={id} type="button" aria-pressed={id === value}
      onClick={() => onChange(id)} className="h-6 cursor-pointer rounded px-2 text-xs font-medium text-muted-foreground outline-none hover:text-foreground focus-visible:ring-2 focus-visible:ring-ring/60 aria-pressed:bg-surface aria-pressed:text-foreground aria-pressed:shadow-xs">
      {text}</button>)}
  </div>
}

function QuickWins({ summary, view, onSelect, onArchive }: {
  summary: InsightsSummaryDTO; view: InsightsView; onSelect: (selection: InsightsView['selection']) => void
  onArchive?: (selection: InsightsView['selection']) => void
}) {
  return <Card title="Quick wins" flush description={`Files ${staleWord(summary.accessTimedFiles)} for ${view.staleDays} days, grouped by type. Largest first.`}>
    {summary.quickWins.length ? <ul className="divide-y divide-divider">{summary.quickWins.map(win => {
      const { label, icon } = categories[win.category]
      const selection = { category: win.category, minAgeDays: view.staleDays }
      const selected = isSelected(view.selection, selection)
      const share = percent(win.totals.sizeBytes, summary.stale.sizeBytes)
      const more = win.extensionCount - win.extensions.length
      return <li key={win.category} className="flex flex-wrap items-center gap-x-4 gap-y-2 px-5 py-3">
        <span className={cn('grid size-8 shrink-0 place-items-center rounded-lg ring-1', toneSoft.blue)}><Icon name={icon} size={15} /></span>
        <span className="grid min-w-[140px] flex-1 gap-0.5">
          <strong className="text-[13px] font-medium">{label}</strong>
          <span className="text-xs text-muted-foreground">{win.extensions.length
            ? win.extensions.map(extension => '.' + extension).join(' ') + (more > 0 ? ` +${more} more` : '') : 'No recognised extension'}</span>
        </span>
        <span className="hidden h-1.5 w-40 overflow-hidden rounded-full bg-subtle sm:block" aria-hidden="true">
          <span className="block h-full rounded-full bg-tone-blue-fg/70" style={{ width: `${share}%` }} /></span>
        <span className="grid w-24 text-right"><strong className="text-[13px] font-semibold tabular-nums">{bytes(win.totals.sizeBytes)}</strong>
          <span className="text-xs text-muted-foreground tabular-nums">{filesLabel(win.totals.fileCount)}</span></span>
        <Button size="sm" aria-pressed={selected} aria-label={`${selected ? 'Clear' : 'Review'} ${label.toLowerCase()} files`}
          onClick={() => onSelect(selected ? undefined : selection)}>{selected ? 'Clear' : 'Review'}</Button>
        {onArchive && <Button size="sm" icon="upload" aria-label={`Archive ${label.toLowerCase()} files`} onClick={() => onArchive(selection)}>Archive</Button>}
      </li>
    })}</ul> : <EmptyState icon="done" title="Nothing stale here">
      No files have been {staleWord(summary.accessTimedFiles)} for {view.staleDays} days. Try a shorter period.</EmptyState>}
  </Card>
}

/** Where the stale files are. Opening a source or folder narrows the whole page to it. */
function Folders({ view, onOpen }: { view: InsightsView; onOpen: (source: string, folder?: string) => void }) {
  const { source, folder, staleDays, basis } = view
  const folders = useInsightFolders({ connectionId: source, folder, staleDays, basis })
  const items = folders.data?.folders ?? []
  const largest = Math.max(0, ...items.map(item => item.stale.sizeBytes))
  const row = (item: InsightFolderDTO) => <>
    <Icon name={item.path === null ? 'file' : item.path ? 'folder' : 'drive'} size={15} className="shrink-0 text-muted-foreground" />
    <span className="min-w-[120px] flex-1 truncate text-left text-[13px] font-medium" title={item.path ?? undefined}>{item.name ?? 'Files in this folder'}</span>
    <span className="hidden h-1.5 w-40 overflow-hidden rounded-full bg-subtle sm:block" aria-hidden="true">
      <span className="block h-full rounded-full bg-tone-blue-fg/70" style={{ width: `${percent(item.stale.sizeBytes, largest)}%` }} /></span>
    <span className="grid w-36 text-right"><strong className="text-[13px] font-semibold tabular-nums">{bytes(item.stale.sizeBytes)}</strong>
      <span className="text-xs text-muted-foreground tabular-nums">{percent(item.stale.sizeBytes, item.source.sizeBytes).toFixed(0)}% of {bytes(item.source.sizeBytes)}</span></span>
  </>
  return <Card title={source ? 'Folders' : 'Sources'} flush
    description={`${source ? 'Folders' : 'Sources'} that hold stale data, most first. Open one to see only what is inside it.`}>
    {folders.isError ? <div className="flex items-center justify-between gap-3 px-5 py-4 text-[13px] text-error">
      <span>Folders could not be loaded.</span><Button size="sm" icon="retry" onClick={() => void folders.refetch()}>Retry</Button></div>
      : !folders.data ? <LoadingRows label="Loading folders" />
      : !items.length ? <EmptyState icon="done" title="Nothing stale here" />
      : <ul aria-busy={folders.isPlaceholderData} className={cn('max-h-[420px] divide-y divide-divider overflow-y-auto', folders.isPlaceholderData && 'opacity-60')}>
        {items.map(item => <li key={item.connectionId + '/' + item.path}>{item.path === null
          ? <div className="flex items-center gap-4 px-5 py-2.5">{row(item)}<span className="size-[14px]" /></div>
          : <button type="button" onClick={() => onOpen(item.connectionId, item.path || undefined)}
            className="flex w-full cursor-pointer items-center gap-4 px-5 py-2.5 outline-none hover:bg-surface-muted focus-visible:ring-2 focus-visible:ring-ring/60 focus-visible:ring-inset">
            {row(item)}<Icon name="chevron" size={14} className="text-muted-foreground" /></button>}</li>)}</ul>}
    {folders.data?.truncated && <p className="border-t border-divider px-5 py-2.5 text-xs text-muted-foreground">Only the {items.length} largest are shown.</p>}
  </Card>
}

function FolderPath({ name, folder, onOpen }: { name?: string; folder: string; onOpen: (folder?: string) => void }) {
  const trail = folderTrail(folder)
  return <nav aria-label="Folder" className="panel flex flex-wrap items-center gap-x-1.5 gap-y-1 px-5 py-3 text-[13px]">
    <Icon name="folderOpen" size={15} className="mr-1 text-muted-foreground" />
    <button type="button" className="cursor-pointer text-muted-foreground hover:text-foreground hover:underline" onClick={() => onOpen()}>{name ?? 'Source'}</button>
    {trail.map(({ name: label, path }, index) => <span key={path} className="flex min-w-0 items-center gap-1.5">
      <span aria-hidden="true" className="text-muted-foreground">/</span>
      {index === trail.length - 1 ? <strong aria-current="page" className="font-medium [overflow-wrap:anywhere]">{label}</strong>
        : <button type="button" className="cursor-pointer text-left text-muted-foreground [overflow-wrap:anywhere] hover:text-foreground hover:underline" onClick={() => onOpen(path)}>{label}</button>}
    </span>)}
    <Button size="sm" variant="quiet" icon="close" className="ml-auto" onClick={() => onOpen()}>Show whole source</Button>
  </nav>
}

function Trend({ view }: { view: InsightsView }) {
  const { source, staleDays, basis } = view
  const trend = useInsightsTrend({ connectionId: source, staleDays, basis })
  const points = trend.data ?? []
  return <Card title="Trend" description={trendChange(points) ?? 'Stale data over time.'}>
    {trend.isError ? <div className="flex items-center justify-between gap-3 text-[13px] text-error">
      <span>The trend could not be loaded.</span><Button size="sm" icon="retry" onClick={() => void trend.refetch()}>Retry</Button></div>
      : !trend.data ? <LoadingRows label="Loading trend" />
      : points.length > 1 ? <div aria-busy={trend.isPlaceholderData} className={cn(trend.isPlaceholderData && 'opacity-60')}><TrendChart key={points[0].day + points.length} points={points} /></div>
      : <p className="text-[13px] text-muted-foreground">{staleDays in staleChoices ? 'Koonj records stale data every day. The trend appears after the second day.'
        : `Trends are recorded for ${Object.values(staleChoices).join(', ').replace(/, ([^,]*)$/, ' and $1')} only.`}</p>}
  </Card>
}

function FileList({ view, accessTimed, locations, navigate, onClear, onArchive }: {
  view: InsightsView; accessTimed: boolean; locations: CatalogLocationDTO[]; navigate: Navigate; onClear: () => void; onArchive?: () => void
}) {
  const [page, setPage] = useState(0)
  const files = useInsightFiles({ ...fileParams(view), page, size: pageSize })
  const { selection } = view
  const nameOf = (id: string) => locations.find(location => location.id === id)?.name ?? '—'
  const columns = column.columns([
    column.display({ id: 'file', header: 'File', meta: { rowHeader: true }, cell: ({ row: { original: file } }) => {
      const href = '/explorer?' + new URLSearchParams({ endpoint: file.connectionId, entry: file.id })
      return <a href={href} onClick={linkHandler(href, navigate)} className="group flex min-w-0 items-center gap-2.5">
        <Icon name={fileIcon(file)} size={15} className="shrink-0 text-muted-foreground" />
        <span className="grid min-w-0"><span className="truncate group-hover:underline group-hover:underline-offset-4">{file.fileName}</span>
          <span className="truncate text-xs font-normal text-muted-foreground" title={file.relativePath}>{file.relativePath}</span></span>
      </a>
    } }),
    column.display({ id: 'size', header: 'Size', meta: { className: 'whitespace-nowrap tabular-nums' }, cell: ({ row }) => bytes(row.original.sizeBytes) }),
    column.display({ id: 'modified', header: 'Last modified', meta: { className: 'whitespace-nowrap' },
      cell: ({ row }) => row.original.lastModifiedAt ? date(row.original.lastModifiedAt) : '—' }),
    ...(accessTimed ? [column.display({ id: 'accessed', header: 'Last accessed', meta: { className: 'whitespace-nowrap' },
      cell: ({ row }) => row.original.lastAccessedAt ? date(row.original.lastAccessedAt) : '—' })] : []),
    column.display({ id: 'location', header: 'Location', cell: ({ row }) => <span className="block truncate">{nameOf(row.original.connectionId)}</span> }),
  ])
  const table = useTable({ features, columns, data: files.data?.content ?? noFiles, getRowId: file => file.id })
  const filters = selection ? filterLabels(view, locations) : []
  const download = useMutation({ mutationFn: () => insightsService.exportFiles(fileParams(view)),
    onSuccess: file => saveFile(file, 'koonj-stale-files.csv'), meta: { errorTitle: 'Could not export files' } })

  return <Card title="Files" flush description={selection ? 'Files in your selection, largest first.' : 'All stale files, largest first. Select a quick win or a heatmap cell to narrow the list.'}
    actions={<>{filters.map(filter => <Badge key={filter} tone="blue">{filter}</Badge>)}
      {selection && <Button size="sm" variant="quiet" icon="close" onClick={onClear}>Clear</Button>}
      {!!files.data?.totalElements && <Button size="sm" icon="download" disabled={download.isPending} onClick={() => download.mutate()}>
        {download.isPending ? 'Exporting…' : 'Export CSV'}</Button>}
      {onArchive && !!files.data?.totalElements && <Button size="sm" variant="primary" icon="upload" onClick={onArchive}>Archive</Button>}</>}>
    {files.isError ? <div className="flex items-center justify-between gap-3 px-5 py-4 text-[13px] text-error">
      <span>Files could not be loaded.</span><Button size="sm" icon="retry" onClick={() => void files.refetch()}>Retry</Button></div>
      : !files.data ? <LoadingRows label="Loading files" />
      : !files.data.totalElements ? <EmptyState icon="search" title="No files match" />
      : <div aria-busy={files.isPlaceholderData} className={cn(files.isPlaceholderData && 'opacity-60')}>
        <div className="overflow-x-auto"><DataTable table={table} className={cn('table-fixed', accessTimed ? 'min-w-[810px]' : 'min-w-[680px]')} aria-label="Files"
          colgroup={<colgroup><col /><col className="w-[110px]" /><col className="w-[130px]" />{accessTimed && <col className="w-[130px]" />}<col className="w-[180px]" /></colgroup>} /></div>
        <div className="catalog-pagination">
          <span aria-live="polite">{filesLabel(files.data.totalElements)} · Page {page + 1} of {count(files.data.totalPages)}</span>
          {files.data.totalPages > 1 && <div className="catalog-page-actions">
            <Button size="sm" disabled={!page} onClick={() => setPage(page - 1)}>Previous</Button>
            <Button size="sm" disabled={page + 1 >= files.data.totalPages} onClick={() => setPage(page + 1)}>Next</Button>
          </div>}
        </div>
      </div>}
  </Card>
}

export default function InsightsPage({ query, navigate }: { query: string; navigate: Navigate }) {
  const view = readView(query)
  const { can } = usePermissions()
  const [archiving, setArchiving] = useState<InsightsView>()
  const canArchive = can('TRANSFER_RUN')
  const fileList = useRef<HTMLDivElement>(null)
  const locations = useCatalogLocations()
  const params = { connectionId: view.source, folder: view.folder, staleDays: view.staleDays, basis: view.basis }
  const summary = useInsightsSummary(params)
  const heatmap = useInsightsHeatmap({ ...params, rows: view.rows })
  const accessTimes = useAccessTimes(view.staleDays, view.basis === 'ACTIVITY')
  const sources = (locations.data ?? []).filter(location => location.active && location.role !== 'TARGET' && !isObjectStorage(location))
  const update = (changes: Partial<InsightsView>) => navigate(viewHref({ ...view, ...changes }), { keepScroll: true })
  const openFolder = (source: string | undefined, folder?: string) => update({ source, folder })
  function select(selection: InsightsView['selection']) {
    update({ selection })
    if (selection) fileList.current?.scrollIntoView({ block: 'start',
      behavior: window.matchMedia('(prefers-reduced-motion: reduce)').matches ? 'auto' : 'smooth' })
  }

  const queries = [locations, summary, heatmap]
  const failure = queries.find(item => item.isError)?.error
  const data = summary.data
  const warnings = view.basis === 'ACTIVITY' ? (accessTimes.data ?? []).filter(item => !view.source || item.connectionId === view.source)
    .flatMap(item => accessWarning(item) ?? []) : []
  const accessTimed = !!data?.accessTimedFiles
  const stale = staleWord(data?.accessTimedFiles)
  const refreshing = summary.isPlaceholderData || heatmap.isPlaceholderData

  return <>
    <PageHeader title="Insights" description="Find files nobody has used in a long time and see how much space they hold."
      actions={<>
        <Select value={view.source ?? all} onValueChange={source => update({ source: source === all ? undefined : source, folder: undefined, selection: undefined })}>
          <SelectTrigger aria-label="Source" className="w-[200px]"><SelectValue placeholder="Unknown source" /></SelectTrigger>
          <SelectContent align="end"><SelectItem value={all}>All sources</SelectItem>{sources.length > 0 && <SelectSeparator />}
            {sources.map(source => <SelectItem key={source.id} value={source.id}>{source.name}</SelectItem>)}</SelectContent>
        </Select>
        <Select value={view.basis} onValueChange={basis => update({ basis: basis as FileActivity, selection: undefined })}>
          <SelectTrigger aria-label="Age based on" className="w-[190px]"><SelectValue /></SelectTrigger>
          <SelectContent align="end">{Object.entries(basisChoices).map(([basis, label]) =>
            <SelectItem key={basis} value={basis}>{label}</SelectItem>)}</SelectContent>
        </Select>
        <Select value={String(view.staleDays)} onValueChange={days => update({ staleDays: Number(days), selection: undefined })}>
          <SelectTrigger aria-label="Stale after" className="w-[220px]"><SelectValue /></SelectTrigger>
          <SelectContent align="end">{Object.entries(view.staleDays in staleChoices ? staleChoices
            : { ...staleChoices, [view.staleDays]: `${view.staleDays} days` }).map(([days, label]) =>
            <SelectItem key={days} value={days}>{stale[0].toUpperCase() + stale.slice(1)} for {label}</SelectItem>)}</SelectContent>
        </Select>
      </>} />
    {failure ? <ApiPageState loadingLabel="Loading insights" error={failure} retrying={queries.some(item => item.isError && item.isFetching)}
      retry={() => { for (const item of queries) if (item.isError) void item.refetch() }} reset={query ? () => navigate('/insights') : undefined} />
      : !data || !heatmap.data || !locations.data ? <ApiPageState loadingLabel="Loading insights" />
      : !data.source.fileCount && view.folder ? <Card><EmptyState icon="folder" title="No files in this folder"
        action={<Button onClick={() => update({ folder: undefined })}>Show whole source</Button>}>It may have been moved or deleted since this link was made.</EmptyState></Card>
      : !data.source.fileCount ? <Card><EmptyState icon="scan" title="No source files cataloged yet"
        action={<Button onClick={() => navigate('/explorer')}>Open catalog</Button>}>
        Scan a local or NAS source in the Catalog to see how old its files are.</EmptyState></Card>
      : <div aria-busy={refreshing} className={cn('grid grid-cols-[minmax(0,1fr)] gap-6 transition-opacity', refreshing && 'opacity-60')}>
        {view.folder && <FolderPath name={locations.data.find(location => location.id === view.source)?.name} folder={view.folder}
          onOpen={folder => openFolder(view.source, folder)} />}
        <StatStrip className="mb-0" label="Stale data summary" items={[
          { id: 'stale', label: 'Stale data', value: bytes(data.stale.sizeBytes), icon: 'clock', tone: 'blue', hint: filesLabel(data.stale.fileCount) },
          { id: 'share', label: 'Share of source data', value: `${percent(data.stale.sizeBytes, data.source.sizeBytes).toFixed(1)}%`, icon: 'drive',
            hint: `of ${bytes(data.source.sizeBytes)} cataloged` },
          { id: 'copies', label: 'Already archived', value: bytes(data.archivedCopies.sizeBytes), icon: 'cloud', tone: 'green',
            hint: 'still on the source, not counted as stale' },
          { id: 'savings', label: 'Potential saving', value: currency.format(monthlySavings(data.stale.sizeBytes)), icon: 'sparkles',
            hint: `per month, illustrative at ${currency.format(savingsRate)}/GB` },
        ]} />
        {data.unclassifiedFiles > 0 && <div role="status" className="panel flex flex-wrap items-center gap-3 px-5 py-3 text-[13px]">
          <Icon name="info" size={15} className="text-muted-foreground" />
          <span className="flex-1">{filesLabel(data.unclassifiedFiles)} {data.unclassifiedFiles === 1 ? 'is' : 'are'} shown as Other until the source is scanned again.</span>
          <Button size="sm" onClick={() => navigate('/explorer')}>Open catalog</Button></div>}
        {warnings.length > 0 && <div role="status" className="panel flex flex-wrap items-center gap-3 px-5 py-3 text-[13px]">
          <Icon name="info" size={15} className="text-muted-foreground" />
          <ul className="grid min-w-[240px] flex-1 gap-1">{warnings.map(warning => <li key={warning}>{warning}</li>)}</ul>
          <Button size="sm" onClick={() => update({ basis: 'MODIFIED', selection: undefined })}>Use last modified</Button></div>}
        <QuickWins summary={data} view={view} onSelect={select}
          onArchive={canArchive ? selection => setArchiving({ ...view, selection }) : undefined} />
        <Folders view={view} onOpen={openFolder} />
        <Card title="Data age" description={`Files with no archive copy, by time since last ${accessTimed ? 'read or modified' : 'modified'}. Select a cell to list its files.`}
          actions={<>
            <Choices label="Heatmap rows" options={rowChoices} value={view.rows} onChange={rows => update({ rows, selection: undefined })} />
            <Choices label="Heatmap values" options={{ bytes: 'Total size', files: 'File count' }} value={view.measure} onChange={measure => update({ measure })} />
          </>}
          footer={<><HeatLegend measure={view.measure} />
            {data.undated.fileCount > 0 && <span>{filesLabel(data.undated.fileCount)} without a modified date not shown.</span>}</>}>
          {heatmap.data.rows.length ? <Heatmap data={heatmap.data} view={view} onSelect={select} />
            : <EmptyState icon="thermometer" title="No files to show">Every cataloged file already has an archive copy.</EmptyState>}
        </Card>
        {!view.folder && <Trend view={view} />}
        <div ref={fileList} className="scroll-mt-20">
          <FileList key={JSON.stringify(fileParams(view))} view={view} accessTimed={accessTimed} locations={locations.data} navigate={navigate}
            onClear={() => select(undefined)} onArchive={canArchive && isArchivable(view) ? () => setArchiving(view) : undefined} />
        </div>
        {archiving && <ArchiveDialog view={archiving} locations={locations.data} label={[archiving.folder, ...filterLabels(archiving, locations.data)].filter(Boolean).join(', ')}
          onClose={() => setArchiving(undefined)} />}
      </div>}
  </>
}
