import type { CSSProperties } from 'react'
import type { InsightsHeatmapDTO } from '../../api/types'
import { Tooltip } from '../../components/ui/tooltip'
import { cn } from '../../lib/utils'
import { Badge, bytes, count, temperatureTone } from '../../shared/ui/primitives'
import { ageLabel, categories, cellSelection, heatStep, heatSteps, isSelected, measureOf, rowChoices, type InsightsView } from './insightsView'

/** One hue, light to dark. It stops at 55% so the theme's ink stays readable on every step, in every theme. */
const fill = (step: number): CSSProperties => step
  ? { background: `color-mix(in srgb, var(--tone-blue-fg) ${step * 11}%, var(--surface))` } : {}

export function HeatLegend({ measure }: { measure: InsightsView['measure'] }) {
  return <span className="flex items-center gap-2 text-xs text-muted-foreground">
    Less
    <span className="flex gap-0.5" aria-hidden="true">{Array.from({ length: heatSteps }, (_, index) =>
      <i key={index} className="size-3.5 rounded-sm" style={fill(index + 1)} />)}</span>
    More {measure === 'bytes' ? 'data' : 'files'}
  </span>
}

/** A table, so every value can be read without relying on colour. Cells with files filter the list below. */
export function Heatmap({ data, view, onSelect }: {
  data: InsightsHeatmapDTO; view: InsightsView; onSelect: (selection: InsightsView['selection']) => void
}) {
  const { measure, rows } = view
  const largest = Math.max(0, ...data.rows.flatMap(row => row.cells.map(cell => measureOf(cell, measure))))
  const format = measure === 'bytes' ? bytes : count
  return <div className="overflow-x-auto" role="region" aria-label="Scrollable heatmap" tabIndex={0}>
    <table className="w-full min-w-[760px] table-fixed border-separate border-spacing-0.5 text-[13px]" aria-label="Files by age">
      <thead><tr>
        <th scope="col" className="w-[150px] px-2 pb-2 text-left align-bottom text-xs font-medium text-muted-foreground">{rowChoices[rows]}</th>
        {data.buckets.map(bucket => <th key={bucket.minDays} scope="col" className="px-1 pb-2 align-bottom text-xs font-medium">
          <span className="grid justify-items-center gap-1">
            <Badge tone={temperatureTone[bucket.temperature]}>{bucket.temperature}</Badge>{ageLabel(bucket.minDays, bucket.maxDays)}
          </span></th>)}
      </tr></thead>
      <tbody>{data.rows.map(row => {
        const label = rows === 'TYPE' ? categories[row.key as keyof typeof categories]?.label ?? row.label : row.label
        return <tr key={row.key}>
          <th scope="row" className="truncate px-2 text-left font-medium" title={label}>{label}</th>
          {row.cells.map((cell, index) => {
            const bucket = data.buckets[index]
            if (!cell.fileCount) return <td key={bucket.minDays} className="h-11 rounded-md bg-surface-muted text-center text-muted-foreground">
              <span aria-hidden="true">·</span><span className="sr-only">No files</span></td>
            const selection = cellSelection(rows, row.key, bucket)
            const selected = isSelected(view.selection, selection)
            const detail = `${bytes(cell.sizeBytes)} in ${count(cell.fileCount)} ${cell.fileCount === 1 ? 'file' : 'files'}`
            return <td key={bucket.minDays} className="h-11 p-0">
              <Tooltip side="top" content={<span className="grid"><strong className="font-medium">{detail}</strong>
                <span>{label} · {ageLabel(bucket.minDays, bucket.maxDays)}</span></span>}>
                <button type="button" aria-pressed={selected} onClick={() => onSelect(selected ? undefined : selection)}
                  aria-label={`${label}, ${ageLabel(bucket.minDays, bucket.maxDays)}: ${detail}`}
                  style={fill(heatStep(measureOf(cell, measure), largest))}
                  className={cn('size-full cursor-pointer rounded-md px-1 text-foreground tabular-nums outline-none hover:ring-2 hover:ring-ring hover:ring-inset focus-visible:ring-2 focus-visible:ring-foreground focus-visible:ring-inset',
                    selected && 'font-semibold ring-2 ring-foreground ring-inset hover:ring-foreground')}>
                  {format(measureOf(cell, measure))}
                </button>
              </Tooltip>
            </td>
          })}
        </tr>
      })}</tbody>
    </table>
  </div>
}
