import { useState, type ReactNode } from 'react'
import { usePermissions } from '../../auth/WorkspacePermissions'
import { useAuth } from '../../auth/AuthProvider'
import { cn } from '../../lib/utils'
import type { Navigate } from '../../shared/ui/feedback'
import { Card, CopyField, PageHeader, linkHandler, toneSoft } from '../../shared/ui/layout'
import { Badge, Button, Icon, type IconName } from '../../shared/ui/primitives'

import { issuesUrl, mailto, supportEmail } from './contact'

/** Facts that help reproduce a problem. `includePrivate` adds the project ID, which belongs in email only. */
export function diagnostics(projectId: string, includePrivate: boolean, now = new Date()) {
  return [
    ['Page', window.location.pathname],
    ['Time (UTC)', now.toISOString()],
    ['Browser', navigator.userAgent],
    ['Screen', `${window.innerWidth}×${window.innerHeight}`],
    ...(includePrivate ? [['Project ID', projectId]] : []),
  ] as [string, string][]
}
const asText = (facts: [string, string][]) => facts.map(([name, value]) => `${name}: ${value}`).join('\n')

function emailHref(projectId: string) {
  const body = ['Describe the problem:', '', '', 'Steps to reproduce:', '1. ', '', 'Expected result:', '', '',
    '— Diagnostics —', asText(diagnostics(projectId, true))].join('\n')
  return mailto({ subject: 'Koonj support request', body })
}

export function issueHref(kind: 'bug' | 'feature') {
  const body = kind === 'bug'
    ? ['### What happened?', '', '', '### Steps to reproduce', '1. ', '', '### What did you expect?', '', '',
      '### Environment', asText(diagnostics('', false)), '',
      '<!-- Issues are public. Remove credentials, hostnames, file paths and project IDs. -->'].join('\n')
    : ['### What problem would this solve?', '', '', '### What would you like Koonj to do?', '', ''].join('\n')
  return `${issuesUrl}/new?` + new URLSearchParams({ title: kind === 'bug' ? '[Bug] ' : '[Feature] ', body })
}

function Channel({ icon, tone, title, badge, description, bestFor, children }: {
  icon: IconName; tone: 'blue' | 'neutral'; title: string; badge: string; description: string; bestFor: string[]; children: ReactNode
}) {
  return <Card className="flex flex-col" bodyClassName="flex flex-1 flex-col gap-4">
    <div className="flex items-start gap-3">
      <span className={cn('grid size-10 shrink-0 place-items-center rounded-xl ring-1', toneSoft[tone])}><Icon name={icon} size={18} /></span>
      <div className="grid min-w-0 gap-1">
        <h2 className="flex flex-wrap items-center gap-2 text-[15px] font-semibold tracking-tight">{title}<Badge>{badge}</Badge></h2>
        <p className="text-[13px] leading-relaxed text-muted-foreground">{description}</p>
      </div>
    </div>
    <ul className="grid gap-1.5 text-[13px]">{bestFor.map(item => <li key={item} className="flex items-start gap-2">
      <Icon name="check" size={14} className="mt-0.5 text-positive" />{item}</li>)}</ul>
    <div className="mt-auto grid gap-3">{children}</div>
  </Card>
}

export default function SupportPage({ navigate, projectId }: { navigate: Navigate; projectId: string }) {
  const { can } = usePermissions()
  const { hasRole } = useAuth()
  const [copied, setCopied] = useState<boolean>()
  const facts = diagnostics(projectId, true)

  async function copyDiagnostics() {
    try {
      await navigator.clipboard.writeText(asText(facts))
      setCopied(true)
    } catch {
      setCopied(false)
    }
  }

  const checks = [
    ...(can('ACTIVITY_VIEW') ? [{ href: '/activities', label: 'Check the activity log', detail: 'Failed jobs list each file’s error and the execution log.', icon: 'activity' as const }] : []),
    ...(can('STORAGE_MANAGE') ? [{ href: '/management', label: 'Test the storage connection', detail: 'Open a connection’s details and run Test Connection.', icon: 'server' as const }] : []),
    ...(can('OBSERVABILITY_VIEW') || hasRole('KOONJ_ADMIN') ? [{ href: '/admin', label: 'Review system status', detail: 'See whether PostgreSQL, RabbitMQ or disk checks are failing.', icon: 'shield' as const }] : []),
    { href: '/settings?section=email', label: 'Check your email preferences', detail: 'Missing notifications are often turned off here.', icon: 'bell' as const },
  ]

  return <>
    <PageHeader title="Support" description="Get help with Koonj, report a bug or suggest an improvement." />
    <div className="grid max-w-[1040px] gap-6">
      <div className="grid gap-6 md:grid-cols-2">
        <Channel icon="mail" tone="blue" title="Email support" badge="Private"
          description="Write to the Koonj team directly. Your message stays between you and us."
          bestFor={['Account, access and project questions', 'Problems that involve your data, paths or hostnames', 'Security concerns']}>
          <CopyField value={supportEmail} label="support email address" />
          <a href={emailHref(projectId)} className="inline-flex h-9 items-center justify-center gap-1.5 rounded-md border border-primary bg-primary px-4 text-[13px] font-medium text-primary-foreground shadow-xs transition-colors hover:bg-primary-hover">
            <Icon name="mail" size={15} />Email support</a>
          <p className="text-xs text-muted-foreground">Opens your mail app with diagnostics already filled in.</p>
        </Channel>
        <Channel icon="code" tone="neutral" title="GitHub Issues" badge="Public"
          description="Track bugs and feature requests in the open, and see what others have already reported."
          bestFor={['Bugs you can reproduce', 'Feature requests and ideas', 'Following progress on a known issue']}>
          <div className="grid grid-cols-2 gap-2">
            <a href={issueHref('bug')} target="_blank" rel="noopener noreferrer"
              className="inline-flex h-9 items-center justify-center gap-1.5 rounded-md border border-border bg-surface px-3 text-[13px] font-medium shadow-xs hover:bg-subtle">
              <Icon name="warning" size={15} />Report a bug<span className="sr-only"> (opens in a new tab)</span></a>
            <a href={issueHref('feature')} target="_blank" rel="noopener noreferrer"
              className="inline-flex h-9 items-center justify-center gap-1.5 rounded-md border border-border bg-surface px-3 text-[13px] font-medium shadow-xs hover:bg-subtle">
              <Icon name="sparkles" size={15} />Request a feature<span className="sr-only"> (opens in a new tab)</span></a>
          </div>
          <a href={issuesUrl} target="_blank" rel="noopener noreferrer"
            className="inline-flex items-center gap-1.5 text-[13px] font-medium text-muted-foreground hover:text-foreground">
            Browse open issues<Icon name="external" size={13} /><span className="sr-only"> (opens in a new tab)</span></a>
          <p className="flex items-start gap-1.5 text-xs text-muted-foreground"><Icon name="shield" size={13} className="mt-px" />
            Issues are visible to everyone. Leave out credentials, hostnames, file paths and project IDs.</p>
        </Channel>
      </div>

      <div className="grid items-start gap-6 lg:grid-cols-[minmax(0,1fr)_minmax(0,1fr)]">
        <Card title="Before you get in touch" description="These often answer the question straight away." flush>
          <ul className="divide-y divide-divider">{checks.map(check => <li key={check.href}>
            <a href={check.href} onClick={linkHandler(check.href, navigate)} className="group flex items-center gap-3 px-5 py-3 transition-colors hover:bg-surface-muted">
              <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground group-hover:text-foreground"><Icon name={check.icon} size={15} /></span>
              <span className="grid min-w-0 flex-1"><span className="text-[13px] font-medium">{check.label}</span>
                <span className="text-xs text-muted-foreground">{check.detail}</span></span>
              <Icon name="chevron" size={14} className="text-muted-foreground" />
            </a>
          </li>)}</ul>
        </Card>
        <Card title="Diagnostics" description="Include these details so we can reproduce the problem."
          footer={<>
            <span role="status" className={copied === false ? 'text-error' : copied ? 'text-positive' : undefined}>
              {copied ? 'Copied to the clipboard.' : copied === false ? 'Clipboard unavailable. Select the text instead.' : 'Project ID is for email only.'}</span>
            <Button size="sm" icon={copied ? 'check' : 'copy'} onClick={() => void copyDiagnostics()}>Copy diagnostics</Button>
          </>}>
          <dl className="grid gap-2.5 text-[13px]">{facts.map(([name, value]) => <div key={name} className="grid grid-cols-[100px_minmax(0,1fr)] gap-3">
            <dt className="text-muted-foreground">{name}</dt><dd className="font-mono text-xs leading-relaxed [overflow-wrap:anywhere]">{value}</dd>
          </div>)}</dl>
        </Card>
      </div>
    </div>
  </>
}
