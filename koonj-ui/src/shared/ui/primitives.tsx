import type { ButtonHTMLAttributes, ReactNode } from 'react'
import {
  Activity, ArrowDown, ArrowRight, ArrowUp, ArrowUpDown, ArrowUpRight, Bell, BriefcaseBusiness, Check, ChevronDown, ChevronRight, Clock, Cloud, CreditCard, Download,
  CornerLeftUp, File, FileArchive, FileAudio, FileCode, FileImage, FileSpreadsheet, FileText, FileVideo, Files, Film, Filter, Folder, FolderOpen, HardDrive, Headset, Home, Info, Layers, Link2, LogOut, Maximize2, Menu, Minimize2, PanelLeft, Pause,
  BookOpen, Bot, CircleCheck, Circle, Code2, Columns3, Copy, Ellipsis, KeyRound, Keyboard, Mail, PanelRight, Pencil, Play, Plus, RotateCw, ScanLine, Search, Server, ShieldCheck, SlidersHorizontal, Sparkles, Square, Star, Thermometer, Trash2, TriangleAlert, Upload, User, Users, X, Zap, type LucideIcon,
} from 'lucide-react'
import { cva, type VariantProps } from 'class-variance-authority'
import { cn } from '../../lib/utils'

const icons = {
  home: Home,
  projects: BriefcaseBusiness,
  folder: Folder,
  activity: Activity,
  server: Server,
  drive: HardDrive,
  cloud: Cloud,
  files: Files,
  bolt: Zap,
  chevron: ChevronRight,
  down: ChevronDown,
  arrow: ArrowRight,
  external: ArrowUpRight,
  upload: Upload,
  download: Download,
  check: Check,
  warning: TriangleAlert,
  bell: Bell,
  pause: Pause,
  play: Play,
  stop: Square,
  link: Link2,
  scan: ScanLine,
  search: Search,
  user: User,
  logout: LogOut,
  file: File,
  info: Info,
  star: Star,
  film: Film,
  close: X,
  clock: Clock,
  retry: RotateCw,
  menu: Menu,
  settings: SlidersHorizontal,
  sidebar: PanelLeft,
  maximize: Maximize2,
  minimize: Minimize2,
  billing: CreditCard,
  support: Headset,
  layers: Layers,
  up: ArrowUp,
  sortDown: ArrowDown,
  sort: ArrowUpDown,
  docs: BookOpen,
  parent: CornerLeftUp,
  folderOpen: FolderOpen,
  filter: Filter,
  columns: Columns3,
  keyboard: Keyboard,
  details: PanelRight,
  fileText: FileText,
  fileImage: FileImage,
  fileVideo: FileVideo,
  fileAudio: FileAudio,
  fileArchive: FileArchive,
  fileCode: FileCode,
  fileSpreadsheet: FileSpreadsheet,
  bot: Bot,
  done: CircleCheck,
  todo: Circle,
  code: Code2,
  copy: Copy,
  more: Ellipsis,
  key: KeyRound,
  mail: Mail,
  edit: Pencil,
  plus: Plus,
  shield: ShieldCheck,
  sparkles: Sparkles,
  thermometer: Thermometer,
  trash: Trash2,
  users: Users,
} satisfies Record<string, LucideIcon>
export type IconName = keyof typeof icons

export function Icon({ name, size = 18, className }: { name: IconName; size?: number; className?: string }) {
  const Glyph = icons[name]
  return <Glyph aria-hidden="true" width={size} height={size} strokeWidth={1.75} className={className} />
}

export const buttonVariants = cva(
  'button inline-flex shrink-0 cursor-pointer items-center justify-center gap-1.5 whitespace-nowrap rounded-md border text-[13px] font-medium leading-none transition-[color,background-color,border-color,box-shadow] outline-none select-none focus-visible:ring-2 focus-visible:ring-ring/60 focus-visible:ring-offset-1 focus-visible:ring-offset-background disabled:pointer-events-none disabled:opacity-50 [&_svg]:pointer-events-none [&_svg]:shrink-0',
  {
    variants: {
      variant: {
        default: 'border-border bg-surface text-foreground shadow-xs hover:bg-subtle',
        primary: 'primary border-primary bg-primary text-primary-foreground shadow-xs hover:bg-primary-hover hover:border-primary-hover',
        quiet: 'quiet border-transparent bg-transparent text-muted-foreground hover:bg-subtle hover:text-foreground',
        danger: 'danger border-danger-border bg-danger-surface text-danger hover:bg-danger-hover',
      },
      size: {
        default: 'h-8 px-3 [&_svg]:size-[15px]',
        sm: 'h-7 px-2 text-xs [&_svg]:size-3.5',
        lg: 'h-9 px-4 [&_svg]:size-4',
        icon: 'icon-button size-8 p-0 [&_svg]:size-4',
      },
    },
    defaultVariants: { variant: 'default', size: 'default' },
  },
)

type ButtonVariant = 'primary' | 'quiet' | 'danger' | ''

export function Button({ icon, variant = '', size, children, className = '', ...props }: ButtonHTMLAttributes<HTMLButtonElement> & {
  icon?: IconName; variant?: ButtonVariant; size?: VariantProps<typeof buttonVariants>['size']; children?: ReactNode
}) {
  const resolvedSize = size ?? (className.split(/\s+/).includes('icon-button') ? 'icon' : 'default')
  return <button type="button" {...props}
    className={cn(buttonVariants({ variant: variant || 'default', size: resolvedSize }), className)}>
    {icon && <Icon name={icon} size={15} />}{children}
  </button>
}

export const badgeVariants = cva(
  'badge inline-flex w-fit shrink-0 items-center gap-1.5 whitespace-nowrap rounded-md border px-1.5 py-0.5 text-[11px] font-medium leading-4',
  {
    variants: {
      tone: {
        neutral: 'border-tone-neutral-border bg-tone-neutral-bg text-tone-neutral-fg',
        yellow: 'border-tone-yellow-border bg-tone-yellow-bg text-tone-yellow-fg',
        blue: 'border-tone-blue-border bg-tone-blue-bg text-tone-blue-fg',
        green: 'border-tone-green-border bg-tone-green-bg text-tone-green-fg',
        purple: 'border-tone-purple-border bg-tone-purple-bg text-tone-purple-fg',
        red: 'border-tone-red-border bg-tone-red-bg text-tone-red-fg',
      },
    },
    defaultVariants: { tone: 'neutral' },
  },
)
type Tone = NonNullable<VariantProps<typeof badgeVariants>['tone']>
const toneOf = (tone?: string): Tone => tone && tone in toneClasses ? tone as Tone : 'neutral'
const toneClasses = { neutral: 1, yellow: 1, blue: 1, green: 1, purple: 1, red: 1 }

export function Badge({ children, tone = 'neutral', dot = false, className }: { children: ReactNode; tone?: string; dot?: boolean; className?: string }) {
  return <span className={cn(badgeVariants({ tone: toneOf(tone) }), className)}>
    {dot && <i className="size-1.5 shrink-0 rounded-full bg-current" />}{children}
  </span>
}

export function Metric({ icon, tone, title, value, children }: {
  icon: IconName; tone: string; title: string; value: string; children?: ReactNode
}) {
  return <article className="panel metric flex min-w-0 flex-col gap-2 p-4">
    <div className="flex items-center justify-between gap-3">
      <h2 className="truncate text-[13px] font-medium text-muted-foreground">{title}</h2>
      <span className={cn('icon-tile size-7 rounded-md', toneOf(tone))}><Icon name={icon} size={15} /></span>
    </div>
    <div className="text-[26px] leading-tight font-semibold tracking-tight tabular-nums">{value}</div>
    {children && <div className="text-xs leading-relaxed text-muted-foreground">{children}</div>}
  </article>
}

export function Progress({ value, label, tone = '' }: { value: number; label: string; tone?: string }) {
  return <div aria-label={label} className={cn('progress h-1.5 overflow-hidden rounded-full bg-subtle', tone)} role="progressbar"
    aria-valuemin={0} aria-valuemax={100} aria-valuenow={Math.round(value)}>
    <span className="block h-full rounded-full bg-track transition-[width] duration-300" style={{ width: `${value}%` }} />
  </div>
}

const counts = new Intl.NumberFormat('en-GB')
const dateFormat = new Intl.DateTimeFormat('en-GB', { day: '2-digit', month: 'short', year: 'numeric', timeZone: 'UTC' })
const timeFormat = new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit', timeZone: 'UTC' })
export const count = (value: number) => counts.format(value)
export const date = (value: string | number) => dateFormat.format(new Date(value))
export const time = (value: string | number) => timeFormat.format(new Date(value)) + ' UTC'
const relativeUnits = [['year', 31_536_000], ['month', 2_592_000], ['week', 604_800], ['day', 86_400], ['hour', 3600], ['minute', 60]] as const
const relativeFormat = new Intl.RelativeTimeFormat('en-GB', { numeric: 'auto', style: 'short' })
/** "3 min ago", "yesterday", "just now": for feeds where the absolute time sits in a tooltip. */
export function relativeTime(value: string | number, now = Date.now()) {
  const seconds = Math.round((new Date(value).getTime() - now) / 1000)
  for (const [unit, size] of relativeUnits) {
    if (Math.abs(seconds) >= size) return relativeFormat.format(Math.trunc(seconds / size), unit)
  }
  return 'just now'
}
export const percent = (done: number, total: number) => total ? Math.min(100, done * 100 / total) : 0
export { bytes } from '../format'
export const duration = (seconds: number) => seconds >= 3600
  ? `${Math.floor(seconds / 3600)}h ${Math.floor(seconds / 60) % 60}m`
  : `${Math.floor(seconds / 60)}m ${String(seconds % 60).padStart(2, '0')}s`

export const statusTone: Record<string, string> = {
  Running: 'blue', Paused: 'yellow', Completed: 'green', 'Partial Failure': 'yellow', Failed: 'red', Cancelled: 'neutral',
  Archived: 'green', 'Purged Stubs': 'purple', 'In Progress': 'blue', 'Local Only': 'neutral',
}
export const storageName: Record<string, string> = { STANDARD: 'Standard', GLACIER_IR: 'Glacier IR', DEEP_ARCHIVE: 'Deep Archive' }
export const temperatureTone = { HOT: 'red', WARM: 'yellow', COLD: 'blue' } as const
