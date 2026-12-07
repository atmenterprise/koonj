import { apiClient, projectHeader } from '../../api/client'
import { Card, CopyField } from '../../shared/ui/layout'
import { Icon } from '../../shared/ui/primitives'

const serverUrl = (path: string) => new URL(path, new URL(apiClient.defaults.baseURL ?? '/', window.location.origin)).href
const apiBase = () => new URL(apiClient.defaults.baseURL ?? '/api/v1', window.location.origin).href.replace(/\/+$/, '')

export function ApiSettings({ projectId }: { projectId: string }) {
  const base = apiBase()
  const example = [
    `curl "${base}/catalog/locations" \\`,
    '  -H "Authorization: Bearer $KOONJ_ACCESS_TOKEN" \\',
    `  -H "${projectHeader}: ${projectId}"`,
  ].join('\n')
  const links = [
    { href: serverUrl('/swagger-ui/start'), title: 'API reference', detail: 'Browse every endpoint and try requests in Swagger UI.', icon: 'docs' as const },
    { href: serverUrl('/v3/api-docs'), title: 'OpenAPI specification', detail: 'Generate typed clients from the OpenAPI 3 JSON document.', icon: 'code' as const },
  ]
  return <>
    <Card title="Endpoint" description="Every request is scoped to a project with the project header.">
      <dl className="grid gap-4 sm:grid-cols-2">
        <div className="grid gap-1.5"><dt className="text-xs font-medium text-muted-foreground">Base URL</dt><dd><CopyField value={base} label="base URL" /></dd></div>
        <div className="grid gap-1.5"><dt className="text-xs font-medium text-muted-foreground">{projectHeader}</dt><dd><CopyField value={projectId} label="project ID" /></dd></div>
      </dl>
    </Card>
    <Card title="Quick start" description="Requests authenticate with an OIDC access token from Koonj’s identity provider. Personal access tokens work only with the MCP endpoint."
      footer={<><span>Requests run with the permissions of the account that owns the token.</span><Icon name="shield" size={15} /></>}>
      <pre className="overflow-x-auto rounded-lg border border-border bg-surface-muted px-4 py-3 text-xs leading-relaxed"><code>{example}</code></pre>
    </Card>
    <ul className="grid gap-3 sm:grid-cols-2">{links.map(link => <li key={link.href}>
      <a href={link.href} target="_blank" rel="noopener noreferrer"
        className="panel group flex h-full items-start gap-3 p-4 transition-[border-color,box-shadow] hover:border-ring hover:shadow-xs">
        <span className="grid size-8 place-items-center rounded-lg border border-border bg-surface-muted text-muted-foreground group-hover:text-foreground"><Icon name={link.icon} size={15} /></span>
        <span className="grid min-w-0 flex-1 gap-0.5"><strong className="text-[13px] font-medium">{link.title}</strong>
          <span className="text-xs leading-relaxed text-muted-foreground">{link.detail}</span></span>
        <Icon name="external" size={14} className="text-muted-foreground" />
        <span className="sr-only">(opens in a new tab)</span>
      </a>
    </li>)}</ul>
  </>
}
