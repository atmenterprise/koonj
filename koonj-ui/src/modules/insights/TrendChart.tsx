import { useState, type KeyboardEvent, type PointerEvent } from 'react'
import type { TrendPointDTO } from '../../api/types'
import { cn } from '../../lib/utils'
import { bytes, count, date, percent } from '../../shared/ui/primitives'
import { axisTop } from './insightsView'

const filesLabel = (value: number) => `${count(value)} ${value === 1 ? 'file' : 'files'}`
const share = ({ source, stale }: TrendPointDTO) => `${percent(stale.sizeBytes, source.sizeBytes).toFixed(1)}%`

/** Stale data per day. Days are placed by date, so a gap in the snapshots shows as a longer step. */
export function TrendChart({ points }: { points: TrendPointDTO[] }) {
  const [active, setActive] = useState<number>()
  const first = Date.parse(points[0].day)
  const span = Date.parse(points[points.length - 1].day) - first
  const top = axisTop(Math.max(...points.map(point => point.stale.sizeBytes)))
  const placed = points.map(point => ({ point, x: (Date.parse(point.day) - first) / span * 100, y: 100 - point.stale.sizeBytes / top * 100 }))
  const line = placed.map(({ x, y }) => `${x},${y}`).join(' ')
  const shown = active === undefined ? undefined : placed[active]

  function track(event: PointerEvent<HTMLDivElement>) {
    const box = event.currentTarget.getBoundingClientRect()
    const x = (event.clientX - box.left) / box.width * 100
    setActive(placed.reduce((nearest, item, index) => Math.abs(item.x - x) < Math.abs(placed[nearest].x - x) ? index : nearest, 0))
  }
  function step(event: KeyboardEvent) {
    const last = points.length - 1
    const current = active ?? last
    const next = { ArrowLeft: Math.max(0, current - 1), ArrowRight: Math.min(last, current + 1), Home: 0, End: last }[event.key]
    if (next === undefined) return
    event.preventDefault()
    setActive(next)
  }

  return <div className="grid gap-2">
    <div className="flex gap-3">
      <div className="relative h-44 w-14 shrink-0 text-right text-xs text-muted-foreground tabular-nums" aria-hidden="true">
        {[top, top / 2, 0].map((value, index) => <span key={value} className="absolute right-0 -translate-y-1/2" style={{ top: `${index * 50}%` }}>{bytes(value)}</span>)}
      </div>
      <div role="slider" tabIndex={0} aria-label="Stale data by day" aria-valuemin={0} aria-valuemax={points.length - 1}
        aria-valuenow={active ?? points.length - 1} aria-valuetext={describe(points[active ?? points.length - 1])}
        onPointerMove={track} onPointerDown={track} onPointerLeave={() => setActive(undefined)} onBlur={() => setActive(undefined)}
        onFocus={event => { if (event.currentTarget.matches(':focus-visible')) setActive(points.length - 1) }} onKeyDown={step}
        className="relative h-44 min-w-0 flex-1 touch-pan-y rounded-sm outline-none focus-visible:ring-2 focus-visible:ring-ring/60">
        {[0, 50, 100].map(y => <i key={y} className={cn('absolute inset-x-0 h-px bg-border', y < 100 && 'opacity-60')} style={{ top: `${y}%` }} />)}
        <svg aria-hidden="true" viewBox="0 0 100 100" preserveAspectRatio="none" className="absolute inset-0 size-full overflow-visible text-tone-blue-fg">
          <polygon points={`0,100 ${line} 100,100`} className="fill-current opacity-10" />
          <polyline points={line} fill="none" stroke="currentColor" strokeWidth="2" vectorEffect="non-scaling-stroke" strokeLinejoin="round" strokeLinecap="round" />
        </svg>
        {shown && <>
          <i className="pointer-events-none absolute inset-y-0 w-px bg-muted-foreground/50" style={{ left: `${shown.x}%` }} />
          <i className="pointer-events-none absolute size-2.5 -translate-1/2 rounded-full bg-tone-blue-fg ring-2 ring-surface"
            style={{ left: `${shown.x}%`, top: `${shown.y}%` }} />
          <div className={cn('pointer-events-none absolute top-1 z-10 grid w-max rounded-md border border-border bg-surface px-2.5 py-1.5 text-xs shadow-md',
            shown.x > 50 ? '-translate-x-[calc(100%+10px)]' : 'translate-x-2.5')} style={{ left: `${shown.x}%` }}>
            <strong className="text-[13px] font-semibold tabular-nums">{bytes(shown.point.stale.sizeBytes)}</strong>
            <span>{filesLabel(shown.point.stale.fileCount)} · {share(shown.point)} of source data</span>
            <span className="text-muted-foreground">{date(shown.point.day)}</span>
          </div>
        </>}
      </div>
    </div>
    <div className="flex justify-between pl-17 text-xs text-muted-foreground" aria-hidden="true">
      <span>{date(points[0].day)}</span><span>{date(points[points.length - 1].day)}</span></div>
    <details className="text-[13px]">
      <summary className="w-fit cursor-pointer text-xs font-medium text-muted-foreground hover:text-foreground">Show as table</summary>
      <div className="mt-2 max-h-60 overflow-auto rounded-md border border-border" tabIndex={0} role="region" aria-label="Stale data by day table">
        <table className="w-full text-left tabular-nums">
          <thead className="sticky top-0 bg-surface-muted text-xs text-muted-foreground"><tr>
            {['Day', 'Stale data', 'Files', 'Share of source'].map(label => <th key={label} scope="col" className="px-3 py-1.5 font-medium">{label}</th>)}</tr></thead>
          <tbody className="divide-y divide-divider">{[...points].reverse().map(point => <tr key={point.day}>
            <th scope="row" className="px-3 py-1.5 font-normal whitespace-nowrap">{date(point.day)}</th>
            <td className="px-3 py-1.5">{bytes(point.stale.sizeBytes)}</td><td className="px-3 py-1.5">{count(point.stale.fileCount)}</td>
            <td className="px-3 py-1.5">{share(point)}</td></tr>)}</tbody>
        </table>
      </div>
    </details>
  </div>
}

function describe(point: TrendPointDTO) {
  return `${date(point.day)}: ${bytes(point.stale.sizeBytes)} in ${filesLabel(point.stale.fileCount)}, ${share(point)} of source data`
}
