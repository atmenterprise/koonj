import { useState } from 'react'
import { useAuth } from '../auth/AuthProvider'
import { ProfileRoles } from '../auth/ProfileRoles'
import { useActivityNotifications } from '../shared/notifications/ActivityNotifications'
import { Icon } from '../shared/ui/primitives'
import { cn } from '../lib/utils'
import {
  DropdownMenu, DropdownMenuContent, DropdownMenuItem, DropdownMenuRadioGroup, DropdownMenuRadioItem, DropdownMenuSeparator,
  DropdownMenuSub, DropdownMenuSubContent, DropdownMenuSubTrigger, DropdownMenuTrigger,
} from '../components/ui/dropdown-menu'

export const themes = [
  { id: 'classic', label: 'Classic', background: '#ffffff', accent: '#18181b' },
  { id: 'professional', label: 'Professional', background: '#ffffff', accent: '#1e3a8a' },
  { id: 'light', label: 'Light', background: '#ffffff', accent: '#e9edf2' },
  { id: 'dark', label: 'Dark', background: '#09090b', accent: '#fafafa' },
  { id: 'sepia', label: 'Sepia', background: '#fbfaf7', accent: '#37352f' },
] as const
export type Theme = typeof themes[number]['id']

/** Account menu: profile, theme, settings and logout. `sidebar` renders the full-width sidebar footer trigger. */
export const docsUrl = 'https://koonj-docs.appsthatmatter.uk/'

export function ProfileMenu({ theme, onThemeChange, navigate, variant = 'compact', collapsed = false }: {
  theme: Theme; onThemeChange: (theme: Theme) => void; navigate: (path: string) => void; variant?: 'compact' | 'sidebar'; collapsed?: boolean
}) {
  const { user, logout } = useAuth()
  const { notify } = useActivityNotifications()
  const [pending, setPending] = useState(false)
  if (!user) return null
  const initials = user.name.split(/\s+/).filter(Boolean).slice(0, 2).map(part => part[0]?.toUpperCase()).join('') || <Icon name="user" size={15} />
  const avatar = <span className="grid size-7 shrink-0 place-items-center rounded-full bg-gradient-to-br from-tone-blue-bg to-tone-purple-bg text-[11px] font-semibold text-tone-blue-fg ring-1 ring-border">{initials}</span>
  const sidebar = variant === 'sidebar'
  return <>
    <DropdownMenu>
      <DropdownMenuTrigger asChild>
        <button type="button" aria-label="User profile" title={sidebar && !collapsed ? undefined : user.name}
          className={cn('profile-trigger flex min-w-0 items-center gap-2 text-[13px] font-medium outline-none transition-colors hover:bg-subtle focus-visible:ring-2 focus-visible:ring-ring/60 data-[state=open]:bg-subtle',
            sidebar ? cn('h-11 w-full rounded-md px-1.5 text-left', collapsed && 'size-9 justify-center px-0')
              : 'h-8 rounded-full p-0.5')}>
          {avatar}
          {sidebar && !collapsed && <>
            <span className="grid min-w-0 flex-1 leading-tight">
              <span className="truncate">{user.name}</span>
              {user.email && <span className="truncate text-[11px] font-normal text-muted-foreground">{user.email}</span>}
            </span>
            <Icon name="sort" size={14} className="shrink-0 text-muted-foreground" />
          </>}
        </button>
      </DropdownMenuTrigger>
      <DropdownMenuContent side={sidebar ? (collapsed ? 'right' : 'top') : 'bottom'} align={sidebar ? 'start' : 'end'}
        className={sidebar && !collapsed ? 'w-[var(--radix-dropdown-menu-trigger-width)] min-w-56' : 'w-64'}>
        <div className="px-2 pt-1.5 pb-2">
          <strong className="block truncate text-[13px] font-semibold">{user.name}</strong>
          {user.email && <p className="truncate text-xs text-muted-foreground">{user.email}</p>}
          <div className="mt-2.5 flex flex-wrap items-center gap-1.5"><span className="sr-only">Workspace roles</span><ProfileRoles roles={user.roles} /></div>
        </div>
        <DropdownMenuSeparator />
        <DropdownMenuSub>
          <DropdownMenuSubTrigger>
            <Icon name="layers" size={16} /><span>Theme</span>
            <span className="ml-auto text-xs text-muted-foreground">{themes.find(option => option.id === theme)?.label}</span>
          </DropdownMenuSubTrigger>
          <DropdownMenuSubContent className="w-44" aria-label="Choose a theme">
            <DropdownMenuRadioGroup value={theme} onValueChange={value => onThemeChange(value as Theme)}>
              {themes.map(option => <DropdownMenuRadioItem key={option.id} value={option.id}>
                <span className="size-3.5 shrink-0 rounded-full ring-1 ring-border" aria-hidden="true"
                  style={{ background: `linear-gradient(135deg, ${option.background} 50%, ${option.accent} 50%)` }} />
                {option.label}
              </DropdownMenuRadioItem>)}
            </DropdownMenuRadioGroup>
          </DropdownMenuSubContent>
        </DropdownMenuSub>
        <DropdownMenuItem onSelect={() => navigate('/settings')}>
          <Icon name="settings" size={16} />Settings
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem onSelect={() => navigate('/billing')}><Icon name="billing" size={16} />Billing</DropdownMenuItem>
        <DropdownMenuItem onSelect={() => navigate('/support')}><Icon name="support" size={16} />Support</DropdownMenuItem>
        <DropdownMenuItem asChild>
          <a href={docsUrl} target="_blank" rel="noreferrer">
            <Icon name="docs" size={16} />Documentation<Icon name="external" size={14} className="ml-auto text-muted-foreground" />
            <span className="sr-only">(opens in a new tab)</span>
          </a>
        </DropdownMenuItem>
        <DropdownMenuSeparator />
        <DropdownMenuItem disabled={pending} onSelect={() => {
          setPending(true)
          void logout().catch(() => notify({ tone: 'error', title: 'Logout failed', detail: 'Try again.' }))
            .finally(() => setPending(false))
        }}><Icon name="logout" size={16} />Logout</DropdownMenuItem>
        <DropdownMenuSeparator />
        <p className="px-2 pt-1 pb-1.5 text-[11px] text-muted-foreground">© 2026 Apps that Matter</p>
      </DropdownMenuContent>
    </DropdownMenu>
  </>
}
