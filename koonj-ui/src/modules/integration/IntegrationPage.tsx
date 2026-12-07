import { useAuth } from '../../auth/AuthProvider'
import { usePermissions } from '../../auth/WorkspacePermissions'
import type { Navigate } from '../../shared/ui/feedback'
import { PageHeader, SectionHeading, SectionLayout, type SectionNavItem } from '../../shared/ui/layout'
import { NotificationSettings } from '../admin/NotificationSettings'
import { ApiSettings } from './ApiSettings'
import { McpSettings } from './McpSettings'

type Section = 'notifications' | 'api' | 'mcp'
const sections: Record<Section, { title: string; description: string }> = {
  notifications: { title: 'Notifications & Alerts', description: 'Deliver job and quota alerts to email and chat channels, and review what was sent.' },
  api: { title: 'APIs', description: 'Automate Koonj from scripts and services with the REST API.' },
  mcp: { title: 'MCP & AI Assistant', description: 'Let AI assistants search and act on this project through Koonj’s MCP endpoint.' },
}

export default function IntegrationPage({ section, navigate, projectId }: {
  section: string | null; navigate: Navigate; projectId: string
}) {
  const { can } = usePermissions()
  const { hasRole } = useAuth()
  const items: SectionNavItem<Section>[] = [
    ...(hasRole('KOONJ_ADMIN') ? [{ id: 'notifications' as const, label: 'Notifications', icon: 'bell' as const, href: '/integration?section=notifications' }] : []),
    ...(can('INTEGRATIONS_MANAGE') ? [{ id: 'api' as const, label: 'APIs', icon: 'code' as const, href: '/integration?section=api' }] : []),
    { id: 'mcp', label: 'MCP & AI Assistant', icon: 'bot', href: '/integration?section=mcp' },
  ]
  const active = (items.find(item => item.id === section) ?? items[0]).id

  return <>
    <PageHeader title="Integration" description="Connect Koonj to the tools your team already uses." />
    <SectionLayout label="Integration sections" items={items} active={active} navigate={navigate}>
      <SectionHeading title={sections[active].title} description={sections[active].description} />
      {active === 'notifications' && <NotificationSettings />}
      {active === 'api' && <ApiSettings projectId={projectId} />}
      {active === 'mcp' && <McpSettings key={projectId} projectId={projectId} />}
    </SectionLayout>
  </>
}
