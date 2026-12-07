import { useState, type MouseEvent, type ReactNode } from 'react'
import { cn } from '../../lib/utils'
import type { Navigate } from './feedback'
import { Button, Icon, type IconName } from './primitives'

type ToneName = 'neutral' | 'yellow' | 'blue' | 'green' | 'purple' | 'red'
/** Static class lists so Tailwind can see every tone it has to generate. */
export const toneSoft: Record<ToneName, string> = {
  neutral: 'bg-tone-neutral-bg text-tone-neutral-fg ring-tone-neutral-border',
  yellow: 'bg-tone-yellow-bg text-tone-yellow-fg ring-tone-yellow-border',
  blue: 'bg-tone-blue-bg text-tone-blue-fg ring-tone-blue-border',
  green: 'bg-tone-green-bg text-tone-green-fg ring-tone-green-border',
  purple: 'bg-tone-purple-bg text-tone-purple-fg ring-tone-purple-border',
  red: 'bg-tone-red-bg text-tone-red-fg ring-tone-red-border',
}
export const toneFill: Record<ToneName, string> = {
  neutral: 'bg-muted-foreground', yellow: 'bg-tone-yellow-fg', blue: 'bg-tone-blue-fg',
  green: 'bg-tone-green-fg', purple: 'bg-tone-purple-fg', red: 'bg-tone-red-fg',
}
const asTone = (tone?: string): ToneName => tone && tone in toneSoft ? tone as ToneName : 'neutral'

/** Lets plain clicks on an in-app link use client-side navigation while modified clicks open a new tab. */
export function linkHandler(href: string, navigate: Navigate) {
  return (event: MouseEvent<HTMLAnchorElement>) => {
    if (event.metaKey || event.ctrlKey || event.shiftKey || event.altKey || event.button !== 0) return
    event.preventDefault()
    navigate(href)
  }
}

/** Page title row: optional eyebrow above the title, a short description, and right-aligned actions. */
export function PageHeader({ title, description, eyebrow, actions, className }: {
  title: ReactNode; description?: ReactNode; eyebrow?: ReactNode; actions?: ReactNode; className?: string
}) {
  return <header className={cn('mb-6 flex flex-wrap items-end justify-between gap-x-6 gap-y-4', className)}>
    <div className="min-w-0">
      {eyebrow && <div className="mb-1.5 flex items-center gap-2 text-xs font-medium text-muted-foreground">{eyebrow}</div>}
      <h1 className="text-2xl leading-tight font-semibold tracking-tight [overflow-wrap:anywhere]">{title}</h1>
      {description && <p className="mt-1.5 max-w-[68ch] text-sm leading-relaxed text-muted-foreground">{description}</p>}
    </div>
    {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
  </header>
}

/**
 * Bordered surface with an optional header and footer, in the style of a settings card:
 * the footer carries a hint on the left and the primary action on the right.
 */
export function Card({ title, description, actions, footer, children, className, bodyClassName, id, flush, ...aria }: {
  title?: ReactNode; description?: ReactNode; actions?: ReactNode; footer?: ReactNode; children?: ReactNode
  className?: string; bodyClassName?: string; id?: string; flush?: boolean; 'aria-label'?: string; tone?: 'danger'
}) {
  const headingId = id ? id + '-title' : undefined
  const danger = aria.tone === 'danger'
  return <section id={id} aria-labelledby={title ? headingId : undefined} aria-label={title ? undefined : aria['aria-label']}
    className={cn('panel overflow-hidden', danger && 'border-danger-border', className)}>
    {(title || actions) && <div className={cn('flex flex-wrap items-start justify-between gap-3 px-5 pt-4', flush ? 'border-b border-border pb-4' : children === undefined ? 'pb-4' : 'pb-0')}>
      <div className="min-w-0">
        {title && <h2 id={headingId} className="text-[15px] font-semibold tracking-tight">{title}</h2>}
        {description && <p className="mt-1 text-[13px] leading-relaxed text-muted-foreground">{description}</p>}
      </div>
      {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
    </div>}
    {children !== undefined && <div className={cn(!flush && 'px-5 py-4', bodyClassName)}>{children}</div>}
    {footer && <div className={cn('flex flex-wrap items-center justify-between gap-3 border-t px-5 py-3 text-[13px] text-muted-foreground',
      danger ? 'border-danger-border bg-danger-hover/40' : 'border-border bg-surface-muted')}>{footer}</div>}
  </section>
}

/** A row of key figures sharing one border, divided by hairlines. Items become filter buttons when `onSelect` is given. */
export function StatStrip({ items, label, selected, onSelect, className }: {
  items: { id: string; label: string; value: ReactNode; hint?: ReactNode; icon?: IconName; tone?: string }[]
  label: string; selected?: string; onSelect?: (id: string) => void; className?: string
}) {
  return <div role={onSelect ? 'group' : 'list'} aria-label={label}
    className={cn('panel mb-6 grid grid-cols-2 overflow-hidden lg:grid-flow-col lg:auto-cols-fr lg:grid-cols-none', className)}>
    {items.map(item => {
      const body = <>
        <span className="flex items-center gap-1.5 text-[13px] font-medium text-muted-foreground">
          {item.icon && <span className={cn('grid size-5 place-items-center rounded ring-1', toneSoft[asTone(item.tone)])}>
            <Icon name={item.icon} size={12} /></span>}
          {item.label}
        </span>
        <span className="text-2xl leading-tight font-semibold tracking-tight tabular-nums">{item.value}</span>
        {item.hint && <span className="text-xs text-muted-foreground">{item.hint}</span>}
      </>
      const cell = 'relative flex min-w-0 flex-col items-start gap-1 border-border p-4 text-left [&:nth-child(n+3)]:border-t lg:[&:nth-child(n+3)]:border-t-0 [&:nth-child(even)]:border-l lg:[&:not(:first-child)]:border-l'
      return onSelect
        ? <button key={item.id} type="button" aria-pressed={selected === item.id} onClick={() => onSelect(item.id)}
          className={cn(cell, 'transition-colors hover:bg-surface-muted aria-pressed:bg-surface-muted',
            'after:absolute after:inset-x-0 after:bottom-0 after:h-0.5 after:bg-transparent aria-pressed:after:bg-foreground')}>{body}</button>
        : <div key={item.id} role="listitem" className={cell}>{body}</div>
    })}
  </div>
}

export function EmptyState({ icon, title, children, action, className }: {
  icon: IconName; title: ReactNode; children?: ReactNode; action?: ReactNode; className?: string
}) {
  return <div role="status" className={cn('flex flex-col items-center gap-2 px-6 py-10 text-center', className)}>
    <span className="mb-1 grid size-10 place-items-center rounded-full border border-border bg-surface-muted text-muted-foreground"><Icon name={icon} size={17} /></span>
    <strong className="text-sm font-medium">{title}</strong>
    {children && <p className="max-w-[46ch] text-[13px] leading-relaxed text-muted-foreground">{children}</p>}
    {action && <div className="mt-2">{action}</div>}
  </div>
}

export type SectionNavItem<T extends string> = { id: T; label: string; icon: IconName; href: string; description?: string }

/**
 * Settings-style page body: a sticky section list on the left (a scrolling row on small screens)
 * and the active section on the right.
 */
export function SectionLayout<T extends string>({ label, items, active, navigate, children }: {
  label: string; items: SectionNavItem<T>[]; active: T; navigate: Navigate; children: ReactNode
}) {
  return <div className="grid items-start gap-6 md:grid-cols-[200px_minmax(0,1fr)] lg:gap-10">
    <nav aria-label={label} className="-mx-1 flex gap-1 overflow-x-auto border-b border-border px-1 pb-2 md:sticky md:top-20 md:mx-0 md:grid md:gap-0.5 md:overflow-visible md:border-0 md:px-0 md:pb-0">
      {items.map(item => <a key={item.id} href={item.href} aria-current={item.id === active ? 'page' : undefined} onClick={linkHandler(item.href, navigate)}
        className="flex h-8 shrink-0 items-center gap-2 rounded-md px-2.5 text-[13px] font-medium whitespace-nowrap text-muted-foreground transition-colors hover:bg-subtle hover:text-foreground aria-[current=page]:bg-subtle aria-[current=page]:text-foreground">
        <Icon name={item.icon} size={15} />{item.label}
      </a>)}
    </nav>
    <div className="grid min-w-0 gap-6">{children}</div>
  </div>
}

/** Heading for the active section inside `SectionLayout`. */
export function SectionHeading({ title, description, actions }: { title: string; description?: ReactNode; actions?: ReactNode }) {
  return <div className="flex flex-wrap items-end justify-between gap-3">
    <div className="min-w-0"><h2 className="text-lg font-semibold tracking-tight">{title}</h2>
      {description && <p className="mt-1 text-[13px] leading-relaxed text-muted-foreground">{description}</p>}</div>
    {actions && <div className="flex flex-wrap items-center gap-2">{actions}</div>}
  </div>
}

/** Monospaced value with a copy-to-clipboard button. */
export function CopyField({ value, label, className }: { value: string; label: string; className?: string }) {
  const [copied, setCopied] = useState<boolean>()
  async function copy() {
    try {
      await navigator.clipboard.writeText(value)
      setCopied(true)
    } catch {
      setCopied(false)
    }
    window.setTimeout(() => setCopied(undefined), 1600)
  }
  return <div className={cn('flex h-9 min-w-0 items-center gap-1 rounded-md border border-border bg-surface-muted pl-3 pr-1', className)}>
    <code className="min-w-0 flex-1 truncate text-xs" title={value}>{value}</code>
    <Button variant="quiet" size="icon" className="size-7" aria-label={'Copy ' + label} icon={copied ? 'check' : 'copy'}
      title={copied ? 'Copied' : copied === false ? 'Clipboard unavailable' : 'Copy'} onClick={() => void copy()} />
    <span className="sr-only" role="status">{copied ? label + ' copied' : ''}</span>
  </div>
}

const avatarTones: ToneName[] = ['blue', 'green', 'purple', 'yellow', 'red', 'neutral']
/** Initials on a tone chosen from the name, so the same person keeps the same colour. */
export function Avatar({ name, size = 28, className }: { name: string; size?: number; className?: string }) {
  const initials = name.split(/[\s@._-]+/).filter(Boolean).slice(0, 2).map(part => part[0]?.toUpperCase()).join('') || '?'
  const tone = avatarTones[[...name].reduce((sum, char) => sum + char.charCodeAt(0), 0) % avatarTones.length]
  return <span aria-hidden="true" style={{ width: size, height: size, fontSize: Math.round(size * 0.38) }}
    className={cn('inline-grid shrink-0 place-items-center rounded-full font-semibold ring-1',
      toneSoft[tone], className)}>{initials}</span>
}

/** Small coloured dot for health or liveness; `pulse` animates it for live data. */
export function StatusDot({ tone, pulse, className }: { tone: ToneName; pulse?: boolean; className?: string }) {
  return <span aria-hidden="true" className={cn('relative inline-flex size-2 shrink-0', className)}>
    {pulse && <span className={cn('absolute inset-0 animate-ping rounded-full opacity-60', toneFill[tone])} />}
    <span className={cn('relative size-2 rounded-full', toneFill[tone])} />
  </span>
}
