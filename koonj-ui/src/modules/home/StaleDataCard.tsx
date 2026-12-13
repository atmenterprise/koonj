import { useInsightsSummary } from '../../api/hooks/queries'
import { cn } from '../../lib/utils'
import type { Navigate } from '../../shared/ui/feedback'
import { linkHandler, toneSoft } from '../../shared/ui/layout'
import { Icon, bytes, count, percent } from '../../shared/ui/primitives'
import { categories, defaultStaleDays, staleWord } from '../insights/insightsView'

/** Headline for the Insights page. Stays hidden until there is stale data to act on. */
export function StaleDataCard({ navigate }: { navigate: Navigate }) {
  const summary = useInsightsSummary({ staleDays: defaultStaleDays, basis: 'ACTIVITY' }).data
  if (!summary?.stale.sizeBytes) return null
  const { stale, source, quickWins } = summary
  return <a href="/insights" onClick={linkHandler('/insights', navigate)}
    className="panel flex items-center gap-4 px-5 py-4 transition-colors hover:bg-surface-muted">
    <span className={cn('grid size-9 shrink-0 place-items-center rounded-lg ring-1', toneSoft.blue)}><Icon name="thermometer" size={17} /></span>
    <span className="grid min-w-0 flex-1 gap-0.5">
      <strong className="text-[15px] font-semibold tracking-tight">{bytes(stale.sizeBytes)} {staleWord(summary.accessTimedFiles)} for {defaultStaleDays}+ days</strong>
      <span className="text-[13px] text-muted-foreground">
        {count(stale.fileCount)} {stale.fileCount === 1 ? 'file' : 'files'}, {percent(stale.sizeBytes, source.sizeBytes).toFixed(0)}% of source data.
        {quickWins[0] && ` Largest type: ${categories[quickWins[0].category].label.toLowerCase()}.`}</span>
    </span>
    <Icon name="arrow" size={15} className="shrink-0 text-muted-foreground" />
  </a>
}
