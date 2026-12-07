import { useMutation, useQuery } from '@tanstack/react-query'
import { useLayoutEffect, useState } from 'react'
import { apiClient, projectHeader } from '../api/client'
import { projectService, type Project } from '../api/services/projectService'
import { AuthGate } from '../auth/AuthGate'
import { useAuth } from '../auth/AuthProvider'
import { WorkspacePermissions } from '../auth/WorkspacePermissions'
import { ActivityNotifications } from '../shared/notifications/ActivityNotifications'
import { ApiPageState } from '../shared/ui/ApiPageState'
import { Button, Icon } from '../shared/ui/primitives'
import { AppProviders } from './AppProviders'
import Console from './Console'

function ActiveProject({ project, projects, onSwitch, refreshMemberships }: {
  project: Project; projects: Project[]; onSwitch: (id: string) => void; refreshMemberships: () => void
}) {
  const [configured, setConfigured] = useState(false)
  useLayoutEffect(() => {
    apiClient.defaults.headers.common[projectHeader] = project.id
    setConfigured(true)
    return () => { delete apiClient.defaults.headers.common[projectHeader] }
  }, [project.id])
  if (!configured) return null
  return <ActivityNotifications><AppProviders>
    <WorkspacePermissions>
      <Console project={project} projects={projects} onProjectSwitch={onSwitch} refreshMemberships={refreshMemberships} />
    </WorkspacePermissions>
  </AppProviders></ActivityNotifications>
}

function SignedInProject({ subject }: { subject?: string }) {
  const { user, logout } = useAuth()
  const session = useQuery({
    queryKey: ['project-session', subject],
    queryFn: ({ signal }) => projectService.session(signal),
    enabled: !!subject,
    meta: { inlineError: true },
    refetchInterval: 60_000,
  })
  const key = 'koonj-project-' + subject
  const stored = sessionStorage.getItem(key)
  const view = session.data?.find(project => project.id === stored)
    ?? session.data?.find(project => project.id === project.defaultProjectId)
  const invitation = sessionStorage.getItem('koonj-invitation')
  const accept = useMutation({
    mutationFn: projectService.accept,
    onSuccess: id => {
      sessionStorage.removeItem('koonj-invitation')
      sessionStorage.setItem(key, id)
      window.location.replace('/Home')
    },
  })

  useLayoutEffect(() => {
    if (view) sessionStorage.setItem(key, view.id)
  }, [key, view])

  function switchProject(id: string) {
    if (id === view?.id || !session.data?.some(project => project.id === id)) return
    sessionStorage.setItem(key, id)
    window.location.replace('/Home')
  }

  return <AuthGate>
    {invitation ? <main className="grid min-h-dvh place-items-center bg-background p-6">
      <section className="w-[min(100%,420px)] rounded-2xl border border-border bg-surface p-8 text-center shadow-pop">
        <span className="mx-auto mb-4 grid size-11 place-items-center rounded-full border border-border bg-surface-muted text-muted-foreground"><Icon name="projects" size={18} /></span>
        <h1 className="text-xl font-semibold tracking-tight">Project invitation</h1>
        <p className="mt-2 text-sm text-muted-foreground">Accept using the account that received the invitation email.</p>
        <p className="mt-1 text-sm text-muted-foreground">Signed in as <span className="font-medium text-foreground">{user?.email ?? user?.name}</span>.</p>
        <div className="mt-6 grid gap-2">
          <Button size="lg" variant="primary" disabled={accept.isPending} onClick={() => accept.mutate(invitation)}>Accept invitation</Button>
          <div className="grid grid-cols-2 gap-2">
            <Button size="lg" disabled={accept.isPending} onClick={() => void logout()}>Switch account</Button>
            <Button size="lg" variant="quiet" disabled={accept.isPending} onClick={() => {
              sessionStorage.removeItem('koonj-invitation')
              window.location.replace('/Home')
            }}>Dismiss</Button>
          </div>
        </div>
        {accept.error && <p role="alert" className="mt-4 text-sm text-error">{accept.error.message}</p>}
      </section>
    </main> : view && session.data ? <ActiveProject key={view.id} project={view} projects={session.data} onSwitch={switchProject}
      refreshMemberships={() => void session.refetch()} />
      : <main className="grid min-h-dvh place-items-center p-6">{session.error ? <div className="grid justify-items-center gap-2">
        <p role="alert" className="text-sm text-error">{session.error.message}</p>
        <ApiPageState loadingLabel="Loading your projects" error={session.error}
          retry={() => void session.refetch()} retrying={session.isFetching} />
      </div> : <ApiPageState loadingLabel="Loading your projects" />}</main>}
  </AuthGate>
}

export function ProjectWorkspace() {
  const { user } = useAuth()
  return <SignedInProject key={user?.id} subject={user?.id} />
}
