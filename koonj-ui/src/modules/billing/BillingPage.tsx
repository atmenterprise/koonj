import { useStorageLocations, useStorageUsage } from '../../api/hooks/queries'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { cn } from '../../lib/utils'
import { LoadingRows } from '../../shared/ui/feedback'
import { Card, EmptyState, PageHeader, StatStrip } from '../../shared/ui/layout'
import { Badge, Icon, bytes, count } from '../../shared/ui/primitives'
import { summarizeUsage } from '../storage/storageUsage'
import { mailto } from '../support/contact'

/**
 * Plan catalogue. Koonj is free today; paid plans are added here when pricing launches.
 * A plan with a `price` shows it; `status` decides whether it is current, available or announced.
 */
type Plan = {
  id: string; name: string; tagline: string; status: 'current' | 'available' | 'coming-soon'
  price?: { amount: string; period?: string }; features: string[]
}
export const plans: Plan[] = [
  {
    id: 'free', name: 'Free', tagline: 'Everything in Koonj, at no cost.', status: 'current',
    price: { amount: 'Free' },
    features: [
      'Local, SMB/NAS and S3-compatible storage',
      'Catalog search, metadata and lineage',
      'Archive and recall with checksum verification',
      'Projects, members and role permissions',
      'Email, Slack, Teams and webhook alerts',
      'MCP endpoint for AI assistants',
    ],
  },
  {
    id: 'paid', name: 'Paid plans', tagline: 'For larger teams that need more from Koonj.', status: 'coming-soon',
    features: ['Pricing is being finalised', 'Your current plan is unaffected'],
  },
]
export const currentPlan = plans.find(plan => plan.status === 'current')!

function PlanCard({ plan }: { plan: Plan }) {
  const current = plan.status === 'current'
  const interest = mailto({ subject: `Koonj ${plan.name}: register interest` })
  return <article className={cn('panel flex flex-col gap-4 p-5', current && 'ring-2 ring-foreground/80', plan.status === 'coming-soon' && 'border-dashed bg-surface-muted')}
    aria-label={`${plan.name} plan`}>
    <div className="flex items-start justify-between gap-3">
      <div><h3 className="text-[15px] font-semibold tracking-tight">{plan.name}</h3>
        <p className="mt-1 text-[13px] text-muted-foreground">{plan.tagline}</p></div>
      {current ? <Badge tone="green" dot>Current plan</Badge> : plan.status === 'coming-soon' ? <Badge tone="purple">Coming soon</Badge> : null}
    </div>
    <div className="flex items-baseline gap-1.5">
      {plan.price ? <><span className="text-3xl font-semibold tracking-tight">{plan.price.amount}</span>
        {plan.price.period && <span className="text-[13px] text-muted-foreground">/ {plan.price.period}</span>}</>
        : <span className="text-[15px] font-medium text-muted-foreground">Pricing to be announced</span>}
    </div>
    <ul className="grid gap-2 text-[13px]">{plan.features.map(feature => <li key={feature} className="flex items-start gap-2">
      <Icon name={current ? 'check' : 'clock'} size={14} className={cn('mt-0.5 shrink-0', current ? 'text-positive' : 'text-muted-foreground')} />{feature}
    </li>)}</ul>
    <div className="mt-auto pt-1">
      {current ? <span className="flex h-9 items-center justify-center rounded-md border border-border text-[13px] font-medium text-muted-foreground">Your plan</span>
        : <a href={interest} className="flex h-9 items-center justify-center gap-1.5 rounded-md border border-border bg-surface text-[13px] font-medium shadow-xs hover:bg-subtle">
          <Icon name="mail" size={14} />Register interest</a>}
    </div>
  </article>
}

function ProjectUsage() {
  const locations = useStorageLocations()
  const usage = useStorageUsage()
  const summary = locations.data && usage.data ? summarizeUsage(locations.data, usage.data) : undefined
  if (locations.isError || usage.isError) return <p className="text-[13px] text-muted-foreground">Usage is unavailable right now.</p>
  if (!summary) return <LoadingRows label="Loading usage" />
  return <StatStrip className="mb-0 shadow-none" label="Usage for this project" items={[
    { id: 'locations', label: 'Storage locations', value: count(locations.data!.length), icon: 'server' },
    { id: 'files', label: 'Cataloged items', value: count(summary.mounted.fileCount + summary.object.fileCount), icon: 'files' },
    { id: 'object', label: 'In object storage', value: bytes(summary.object.sizeBytes), icon: 'cloud', tone: 'blue' },
    { id: 'reclaimed', label: 'Space reclaimed', value: bytes(summary.reclaimed.sizeBytes), icon: 'check', tone: 'green' },
  ]} />
}

export default function BillingPage() {
  const { can } = usePermissions()
  return <>
    <PageHeader title="Billing" description="Your plan, usage and billing details." />
    <div className="grid max-w-[1040px] gap-6">
      <Card>
        <div className="flex flex-wrap items-center gap-4">
          <span className="grid size-11 place-items-center rounded-xl bg-tone-green-bg text-tone-green-fg ring-1 ring-tone-green-border"><Icon name="sparkles" size={20} /></span>
          <div className="grid min-w-0 flex-1 gap-0.5">
            <span className="text-xs font-medium text-muted-foreground">Current plan</span>
            <h2 className="flex items-center gap-2 text-xl font-semibold tracking-tight">{currentPlan.name}<Badge tone="green" dot>Active</Badge></h2>
            <p className="text-[13px] text-muted-foreground">Koonj is free to use. There’s nothing to pay and no payment method to add.</p>
          </div>
          <dl className="flex gap-8 text-[13px]">
            <div className="grid gap-0.5"><dt className="text-xs text-muted-foreground">Amount due</dt><dd className="text-lg font-semibold tabular-nums">None</dd></div>
            <div className="grid gap-0.5"><dt className="text-xs text-muted-foreground">Next invoice</dt><dd className="text-lg font-semibold">—</dd></div>
          </dl>
        </div>
      </Card>

      {can('STORAGE_VIEW') && <Card title="Usage" description="This project’s current footprint. The Free plan sets no limits; your administrator may set usage limits for this deployment.">
        <ProjectUsage />
      </Card>}

      <section aria-labelledby="plans-title" className="grid gap-3">
        <div><h2 id="plans-title" className="text-lg font-semibold tracking-tight">Plans</h2>
          <p className="mt-1 text-[13px] text-muted-foreground">Paid plans for larger teams are on the way. Free stays available.</p></div>
        <div className="grid gap-4 md:grid-cols-2">{plans.map(plan => <PlanCard key={plan.id} plan={plan} />)}</div>
      </section>

      <div className="grid gap-6 md:grid-cols-2">
        <Card title="Payment method" description="Not needed on the Free plan.">
          <div className="flex items-center gap-3 rounded-lg border border-dashed border-border px-4 py-3 text-[13px] text-muted-foreground">
            <Icon name="billing" size={16} />No card on file</div>
        </Card>
        <Card title="Invoices" flush>
          <EmptyState icon="fileText" title="No invoices" className="py-6">Invoices will appear here if you move to a paid plan.</EmptyState>
        </Card>
      </div>
    </div>
  </>
}
