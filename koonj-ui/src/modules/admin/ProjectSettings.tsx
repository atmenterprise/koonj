import { lazy, Suspense, useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { projectService, type Project } from '../../api/services/projectService'
import { Dialog, LoadingRows } from '../../shared/ui/feedback'
import { Avatar, Card, CopyField, EmptyState, PageHeader } from '../../shared/ui/layout'
import { Badge, Button, Icon, count, date } from '../../shared/ui/primitives'
import { ConnectorCatalogSettings, ProjectConnectorSettings } from './ConnectorSettings'

const ChannelEditor = lazy(() => import('./NotificationSettings').then(module => ({ default: module.ChannelEditor })))

export function ProjectSettings({ project, refreshMemberships, canConfigureChannels, canEnableConnectors, projectCount, projects, onProjectSwitch }: {
  project: Project; projectCount: number; canConfigureChannels?: boolean; refreshMemberships: () => void
  /** Shows the project's storage connectors when set; true when the user may enable or disable them. */
  canEnableConnectors?: boolean
  projects?: Project[]; onProjectSwitch?: (id: string) => void
}) {
  const cache = useQueryClient()
  const [name, setName] = useState('')
  const [editing, setEditing] = useState(false)
  const [action, setAction] = useState<'create' | 'rename' | 'delete'>()
  const [email, setEmail] = useState('')
  const id = project.id
  const admin = project.role === 'ADMIN'
  const members = useQuery({ queryKey: ['members', id], queryFn: ({ signal }) => projectService.members(id, signal) })
  const invites = useQuery({ queryKey: ['invitations', id], enabled: admin, refetchInterval: 15000,
    queryFn: ({ signal }) => projectService.invitations(id, signal) })
  const settings = useQuery({ queryKey: ['invitation-channel', id], enabled: admin,
    queryFn: ({ signal }) => projectService.emailSettings(id, signal) })
  const selected = settings.data?.channels.find(channel => channel.id === settings.data.selected)
  const selectChannel = useMutation({
    mutationFn: (channelId: string) => projectService.selectChannel(id, channelId),
    onSettled: () => cache.invalidateQueries({ queryKey: ['invitation-channel', id] }),
  })
  const change = useMutation({
    mutationFn: (work: () => Promise<unknown>) => work(),
    onSuccess: async () => {
      refreshMemberships()
      await Promise.all(['members', 'invitations'].map(key => cache.invalidateQueries({ queryKey: [key, id] })))
    },
  })
  const updateProject = useMutation({
    mutationFn: async (operation: 'create' | 'rename' | 'delete') => {
      if (operation === 'delete') await projectService.delete(id)
      else if (operation === 'rename') await projectService.rename(id, name.trim())
      else return projectService.create(name.trim())
    },
    onSuccess: () => { setAction(undefined); refreshMemberships() },
  })
  function openDialog(operation: 'create' | 'rename' | 'delete') {
    updateProject.reset()
    setName(operation === 'rename' ? project.name : '')
    setAction(operation)
  }
  function closeDialog() {
    if (!updateProject.isPending) setAction(undefined)
  }
  const dialogTitle = action === 'delete' ? 'Delete project' : action === 'rename' ? 'Rename project' : 'Create project'
  const error = settings.error ?? selectChannel.error ?? members.error ?? invites.error ?? change.error
  const canInvite = !!selected && !selectChannel.isPending && !change.isPending
  const adminCount = members.data?.filter(member => member.role === 'ADMIN').length ?? 0
  const otherProjects = projects?.filter(item => item.id !== id) ?? []

  return <>
    <PageHeader eyebrow={<><Icon name="projects" size={13} />Project</>}
      title={<span className="flex items-center gap-3"><Avatar name={project.name} size={36} className="rounded-lg" />{project.name}</span>}
      description="Manage who can access this project and how invitations are delivered."
      actions={<Button icon="plus" variant="primary" onClick={() => openDialog('create')}>Create project</Button>} />

    {action && <Dialog title={dialogTitle} onClose={closeDialog}>
      <form onSubmit={event => { event.preventDefault(); updateProject.mutate(action) }}>
        <div className="dialog-body">
          {action === 'delete' ? <p>Delete <strong>{project.name}</strong>? All members will lose access and pending invitations will be revoked.</p>
            : <label>Project name<input autoFocus required maxLength={100} value={name} disabled={updateProject.isPending}
              onChange={event => setName(event.target.value)} />
              <small>{action === 'create' ? 'You become the administrator of the new project. Switch to it from the project switcher.'
                : 'Members see the new name the next time they load the console.'}</small></label>}
          {updateProject.error && <p className="ops-error" role="alert">{updateProject.error.message}</p>}
        </div>
        <div className="dialog-footer">
          <Button onClick={closeDialog} disabled={updateProject.isPending}>Cancel</Button>
          <Button type="submit" variant={action === 'delete' ? 'danger' : 'primary'}
            disabled={updateProject.isPending || (action !== 'delete' && !name.trim())}>{dialogTitle}</Button>
        </div>
      </form>
    </Dialog>}

    <div className="grid max-w-[920px] gap-6">
      {updateProject.data && <p role="status" className="rounded-lg border border-tone-green-border bg-tone-green-bg px-4 py-2.5 text-[13px] text-tone-green-fg">
        Created {updateProject.data.name}. Select it in the project switcher.</p>}
      {error && <p role="alert" className="rounded-lg border border-danger-border bg-danger-hover px-4 py-2.5 text-[13px] text-error">{error.message}</p>}

      <Card id="project-general" title="General" description="Basic details for this project."
        footer={admin && <><span>Only administrators can change the project name.</span>
          <Button icon="edit" onClick={() => openDialog('rename')}>Rename project</Button></>}>
        <dl className="grid gap-4 sm:grid-cols-[minmax(0,1fr)_minmax(0,1.4fr)_auto]">
          <div className="grid gap-1.5"><dt className="text-xs font-medium text-muted-foreground">Name</dt>
            <dd className="flex h-9 items-center text-[13px] font-medium">{project.name}</dd></div>
          <div className="grid min-w-0 gap-1.5"><dt className="text-xs font-medium text-muted-foreground">Project ID</dt>
            <dd><CopyField value={project.id} label="project ID" /></dd></div>
          <div className="grid gap-1.5"><dt className="text-xs font-medium text-muted-foreground">Your role</dt>
            <dd className="flex h-9 items-center"><Badge tone={admin ? 'blue' : 'neutral'}>{admin ? 'Administrator' : 'Member'}</Badge></dd></div>
        </dl>
      </Card>

      <Card id="project-members" title={<span className="flex items-center gap-2">Members
        {members.data && <Badge>{count(members.data.length)}</Badge>}</span>}
        description={admin ? 'People with access to this project. Invite teammates by email.' : 'People with access to this project.'} flush>
        {admin && <div className="grid gap-3 border-b border-border bg-surface-muted px-5 py-4">
          <form className="flex flex-wrap items-end gap-2" onSubmit={event => {
            event.preventDefault()
            if (canInvite) change.mutate(() => projectService.invite(id, email.trim()), { onSuccess: () => setEmail('') })
          }}>
            <label className="grid min-w-[220px] flex-1 gap-1.5 text-[13px] font-medium">Recipient email
              <input className="h-9 px-3" required type="email" placeholder="teammate@example.com" disabled={!canInvite} maxLength={320}
                value={email} onChange={e => setEmail(e.target.value)} /></label>
            <Button type="submit" size="lg" variant="primary" icon="mail" disabled={!canInvite}>Invite by email</Button>
          </form>
          <div className="flex flex-wrap items-center gap-x-3 gap-y-2 text-xs text-muted-foreground">
            <span>{selected ? 'Invitations are sent through ' + selected.name + '.' : 'Select an enabled email channel to invite members.'}</span>
            <label className="flex items-center gap-2"><span className="sr-only">Invitation channel</span>
              <select className="[--select-height:28px] text-xs" value={selected?.id ?? ''}
                disabled={settings.isPending || selectChannel.isPending || !settings.data?.channels.length}
                onChange={e => selectChannel.mutate(e.target.value)}>
                <option value="" disabled>{settings.isPending ? 'Loading channels…' : settings.data?.channels.length ? 'Select a channel' : 'No enabled email channels'}</option>
                {settings.data?.channels.map(channel => <option key={channel.id} value={channel.id}>{channel.name}</option>)}
              </select></label>
            {canConfigureChannels && <Button size="sm" variant="quiet" icon="settings" aria-expanded={editing} onClick={() => setEditing(!editing)}>Configure email channel</Button>}
            {!canConfigureChannels && settings.data?.channels.length === 0 && <span>Ask a Koonj administrator to configure an email channel.</span>}
          </div>
          {editing && <Suspense fallback={<LoadingRows label="Loading email settings" />}>
            <ChannelEditor emailOnly close={() => setEditing(false)} onSaved={channel => selectChannel.mutate(channel.id)} />
          </Suspense>}
        </div>}
        {members.isPending ? <LoadingRows label="Loading members" /> : <ul className="divide-y divide-divider">{members.data?.map(member => <li key={member.subject}
          className="flex flex-wrap items-center gap-3 px-5 py-3">
          <Avatar name={member.displayName || member.email || '?'} size={32} />
          <span className="grid min-w-0 flex-1"><strong className="truncate text-[13px] font-medium">{member.displayName}</strong>
            <span className="truncate text-xs text-muted-foreground">{member.email}</span></span>
          {member.personalOwner && <Badge>Owner</Badge>}
          <Badge tone={member.role === 'ADMIN' ? 'blue' : 'neutral'}>{member.role === 'ADMIN' ? 'Administrator' : 'Member'}</Badge>
          {admin && !member.personalOwner && (member.role !== 'ADMIN' || adminCount > 1) &&
            <Button size="sm" variant="quiet" disabled={change.isPending} aria-label={`Remove ${member.displayName}`}
              onClick={() => change.mutate(() => projectService.remove(id, member.subject))}>Remove</Button>}
        </li>)}</ul>}
      </Card>

      {admin && <Card id="project-invitations" title="Pending invitations" description="Invitations expire if they are not accepted in time." flush>
        {invites.isPending ? <LoadingRows label="Loading invitations" /> : invites.data?.length ? <ul className="divide-y divide-divider">{invites.data.map(invite => {
          const expired = Date.parse(invite.expiresAt) <= Date.now()
          return <li key={invite.id} className="flex flex-wrap items-center gap-3 px-5 py-3">
            <span className="grid size-8 place-items-center rounded-full border border-dashed border-border text-muted-foreground"><Icon name="mail" size={14} /></span>
            <span className="grid min-w-0 flex-1"><strong className="truncate text-[13px] font-medium">{invite.email}</strong>
              <span className="text-xs text-muted-foreground">{expired ? 'Expired' : 'Expires'} {date(invite.expiresAt)}</span></span>
            <Badge tone={expired ? 'red' : invite.delivery === 'FAILED' ? 'red' : invite.delivery === 'SENT' ? 'green' : 'neutral'}>{expired ? 'EXPIRED' : invite.delivery}</Badge>
            <Button size="sm" icon="retry" disabled={!canInvite} onClick={() => change.mutate(() => projectService.resend(id, invite.id))}>Resend</Button>
            <Button size="sm" variant="quiet" disabled={change.isPending} onClick={() => change.mutate(() => projectService.revoke(id, invite.id))}>Revoke</Button>
          </li>
        })}</ul> : <EmptyState icon="mail" title="No pending invitations" className="py-6" />}
      </Card>}

      {canEnableConnectors !== undefined && <><ProjectConnectorSettings canEnable={canEnableConnectors} />
        <ConnectorCatalogSettings /></>}

      {onProjectSwitch && otherProjects.length > 0 && <Card id="project-switch" title="Your other projects" description="Projects you belong to. Switching reloads the console." flush>
        <ul className="divide-y divide-divider">{otherProjects.map(item => <li key={item.id} className="flex items-center gap-3 px-5 py-3">
          <Avatar name={item.name} size={28} className="rounded-md" />
          <span className="grid min-w-0 flex-1"><strong className="truncate text-[13px] font-medium">{item.name}</strong>
            <span className="text-xs text-muted-foreground">{item.role === 'ADMIN' ? 'Administrator' : 'Member'}{item.id === item.defaultProjectId ? ' · Default' : ''}</span></span>
          <Button size="sm" onClick={() => onProjectSwitch(item.id)}>Switch</Button>
        </li>)}</ul>
      </Card>}

      {admin && <Card id="project-danger" tone="danger" title="Danger zone"
        description="Deleting a project revokes access for every member and cancels pending invitations. This cannot be undone."
        footer={<><span>{projectCount <= 1 ? 'You must have at least one project.' : 'Make sure nobody still needs this project.'}</span>
          <Button variant="danger" disabled={projectCount <= 1}
            title={projectCount <= 1 ? 'You must have at least one project' : undefined}
            onClick={() => openDialog('delete')}>Delete project</Button></>} />}
    </div>
  </>
}
