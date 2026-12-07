import { useId, useState, type KeyboardEvent } from 'react'
import { useAuth } from '../../auth/AuthProvider'
import { EmailNotificationPreferences } from '../../auth/EmailNotificationPreferences'
import { ProfileRoles } from '../../auth/ProfileRoles'
import { Icon } from '../../shared/ui/primitives'

const sections = [
  { id: 'profile', label: 'Profile', icon: 'user', description: 'Your account details from the identity provider.' },
  { id: 'email', label: 'Email notifications', icon: 'bell', description: 'Choose which activity emails you receive.' },
] as const

export type SettingsSection = typeof sections[number]['id']

/** Account settings as a full page: a section list on the left and the selected section on the right. */
export default function SettingsPage({ section, navigate }: { section: string | null; navigate: (path: string) => void }) {
  const { user } = useAuth()
  const id = useId()
  const current = sections.find(item => item.id === section) ?? sections[0]
  const [emailVisited, setEmailVisited] = useState(current.id === 'email')
  if (!user) return null

  function select(next: SettingsSection) {
    if (next === 'email') setEmailVisited(true)
    navigate(next === 'profile' ? '/settings' : '/settings?' + new URLSearchParams({ section: next }))
  }

  function move(event: KeyboardEvent<HTMLButtonElement>, index: number) {
    const offset = event.key === 'ArrowUp' || event.key === 'ArrowLeft' ? -1 : event.key === 'ArrowDown' || event.key === 'ArrowRight' ? 1 : 0
    if (!offset && event.key !== 'Home' && event.key !== 'End') return
    event.preventDefault()
    const next = sections[event.key === 'Home' ? 0 : event.key === 'End' ? sections.length - 1
      : (index + offset + sections.length) % sections.length].id
    select(next)
    document.getElementById(id + '-tab-' + next)?.focus()
  }

  return <>
    <header className="page-heading"><div><h1>Settings</h1><p>Manage your profile and notification preferences.</p></div></header>
    <div className="settings-layout">
      <nav className="settings-nav" role="tablist" aria-label="Settings sections" aria-orientation="vertical">
        {sections.map((item, index) => <button key={item.id} id={id + '-tab-' + item.id} type="button" role="tab"
          aria-selected={current.id === item.id} aria-controls={id + '-panel-' + item.id} tabIndex={current.id === item.id ? 0 : -1}
          onClick={() => select(item.id)} onKeyDown={event => move(event, index)}>
          <Icon name={item.icon} size={15} />{item.label}
        </button>)}
      </nav>
      {sections.map(item => <section key={item.id} className="panel settings-panel" role="tabpanel" id={id + '-panel-' + item.id}
        aria-labelledby={id + '-tab-' + item.id} hidden={current.id !== item.id}>
        <div className="settings-section-header"><h2>{item.label}</h2><p>{item.description}</p></div>
        <div className="settings-section-body">
          {item.id === 'profile' ? <dl className="settings-profile">
            <div><dt>Name</dt><dd>{user.name}</dd></div>
            <div><dt>Email</dt><dd>{user.email || 'No email address on file'}</dd></div>
            <div><dt>Workspace roles</dt><dd><ProfileRoles roles={user.roles} /></dd></div>
          </dl> : (emailVisited || current.id === 'email') && <EmailNotificationPreferences key={user.id} subject={user.id} />}
        </div>
      </section>)}
    </div>
  </>
}
