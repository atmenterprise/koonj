import { useEffect, useRef, useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { projectHeader } from '../../api/client'
import { mcpService, mcpUrl, testMcpConnection, type CreatedToken, type PersonalAccessToken } from '../../api/services/mcpService'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Dialog, LoadingRows } from '../../shared/ui/feedback'
import { Card, CopyField, EmptyState } from '../../shared/ui/layout'
import { Badge, Button, Icon, date, time } from '../../shared/ui/primitives'

const clients = [
  { id: 'claude', label: 'Claude Desktop' },
  { id: 'cursor', label: 'Cursor' },
  { id: 'windsurf', label: 'Windsurf' },
  { id: 'generic', label: 'Generic MCP / LangChain' },
] as const
type Client = typeof clients[number]['id']

const instructions: Record<Client, string> = {
  claude: 'In claude_desktop_config.json, set the absolute paths to Node and the Koonj mcp-bridge.mjs script, then restart Claude Desktop.',
  cursor: 'Save in ~/.cursor/mcp.json or a private .cursor/mcp.json file.',
  windsurf: 'Save in ~/.codeium/windsurf/mcp_config.json, then refresh MCP servers in Windsurf.',
  generic: 'Leave the first curl command running. Reuse the exports in a second terminal, set KOONJ_MCP_MESSAGE_URL from the endpoint event, then send the JSON-RPC requests.'
}

function configuration(client: Client, projectId: string, bridge: string, node: string, secret?: string) {
  const url = mcpUrl().href
  const token = secret ?? 'YOUR_KOONJ_TOKEN'
  const headers = { Authorization: 'Bearer ' + token, [projectHeader]: projectId }
  const shell = (value: string) => "'" + value.replaceAll("'", "'\"'\"'") + "'"
  if (client === 'generic') {
    const messageUrl = new URL(url)
    messageUrl.pathname = messageUrl.pathname.replace(/\/sse$/, '/message')
    const rpc = (method: string, id?: number, params?: object) =>
      'mcp_post ' + shell(JSON.stringify({ jsonrpc: '2.0', id, method, params }))
    return [
      'export KOONJ_MCP_URL=' + shell(url),
      'export KOONJ_PROJECT=' + shell(projectId),
      'export KOONJ_TOKEN=' + shell(token),
      '',
      'curl -N -H "Accept: text/event-stream" \\',
      '  -H "Authorization: Bearer $KOONJ_TOKEN" \\',
      '  -H "X-Koonj-Project: $KOONJ_PROJECT" "$KOONJ_MCP_URL"',
      '',
      'export KOONJ_MCP_MESSAGE_URL=' + shell(messageUrl.href + '?sessionId=SESSION_ID_FROM_ENDPOINT_EVENT'),
      'mcp_post() {',
      '  curl -fsS "$KOONJ_MCP_MESSAGE_URL" -H "Authorization: Bearer $KOONJ_TOKEN" \\',
      '    -H "X-Koonj-Project: $KOONJ_PROJECT" -H "Content-Type: application/json" -d "$1"',
      '}',
      rpc('initialize', 1, { protocolVersion: '2024-11-05', capabilities: {}, clientInfo: { name: 'curl', version: '1' } }),
      '# Wait for the initialize response on the SSE stream.',
      rpc('notifications/initialized'),
      rpc('tools/list', 2),
    ].join('\n')
  }
  const entry = client === 'claude' ? {
    command: node || '/absolute/path/to/node',
    args: [bridge || '/absolute/path/to/mcp-bridge.mjs', '--url', url, '--project', projectId],
    env: { KOONJ_TOKEN: token },
  } : client === 'windsurf' ? { serverUrl: url, headers } : { url, headers }
  return JSON.stringify({ mcpServers: { koonj: entry } }, null, 2)
}

function timestamp(value?: string | null, empty = 'Never') {
  return value ? <time dateTime={value}>{date(value)} · {time(value)}</time> : empty
}

export function McpSettings({ projectId }: { projectId: string }) {
  const client = useQueryClient()
  const tokenKey = ['account', projectId, 'tokens']
  const tokens = useQuery({ queryKey: tokenKey, queryFn: ({ signal }) => mcpService.tokens(signal) })
  const permissions = useQuery({ queryKey: ['account', projectId, 'mcp-tools'], queryFn: ({ signal }) => mcpService.permissions(signal) })
  const reachable = useQuery({ queryKey: ['mcp', 'reachable'], queryFn: ({ signal }) => mcpService.reachable(signal), retry: false })
  const [generating, setGenerating] = useState(false)
  const [pending, setPending] = useState(false)
  const [generationError, setGenerationError] = useState<string>()
  const [generated, setGenerated] = useState<CreatedToken>()
  const [revoking, setRevoking] = useState<PersonalAccessToken>()
  const [selected, setSelected] = useState<Client>('claude')
  const [bridge, setBridge] = useState('')
  const [node, setNode] = useState('')
  const [copyStatus, setCopyStatus] = useState('')
  const [secretCopied, setSecretCopied] = useState(false)
  const [testing, setTesting] = useState(false)
  const [testResult, setTestResult] = useState<Set<string>>()
  const [testError, setTestError] = useState('')
  const testAbort = useRef<AbortController | null>(null)
  useEffect(() => () => testAbort.current?.abort(), [])

  function clearGenerated() {
    testAbort.current?.abort()
    testAbort.current = null
    setGenerated(undefined)
    setTesting(false)
    setTestResult(undefined)
    setTestError('')
    setCopyStatus('')
    setSecretCopied(false)
  }

  const revoke = useMutation({
    mutationFn: mcpService.revoke,
    onSuccess: async (_, id) => {
      if (generated?.metadata.id === id) clearGenerated()
      setRevoking(undefined)
      await client.invalidateQueries({ queryKey: tokenKey })
    },
  })

  async function generate(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    const form = new FormData(event.currentTarget)
    const expires = String(form.get('expiresAt') ?? '')
    setPending(true)
    setGenerationError(undefined)
    try {
      const result = await mcpService.create(String(form.get('name')).trim(), expires ? new Date(expires).toISOString() : undefined)
      clearGenerated()
      setGenerated(result)
      void client.invalidateQueries({ queryKey: tokenKey })
    } catch (failure) {
      setGenerationError(failure instanceof Error ? failure.message : 'Could not generate the token.')
    } finally {
      setPending(false)
    }
  }

  async function copy(value: string, secret = false) {
    try {
      await navigator.clipboard.writeText(value)
      if (secret) setSecretCopied(true)
      setCopyStatus(secret ? 'Token copied.' : 'Configuration copied.')
    } catch {
      setCopyStatus('Clipboard unavailable. Select and copy the text manually.')
    }
  }

  async function liveTest() {
    if (!generated) {
      void reachable.refetch()
      return
    }
    const abort = new AbortController()
    testAbort.current = abort
    setTesting(true)
    setTestResult(undefined)
    setTestError('')
    try {
      const names = await testMcpConnection(generated.token, projectId, abort)
      if (testAbort.current === abort) setTestResult(names)
      void client.invalidateQueries({ queryKey: tokenKey })
    } catch (failure) {
      if (testAbort.current === abort) setTestError(failure instanceof Error ? failure.message : 'MCP connection failed.')
    } finally {
      if (testAbort.current === abort) {
        testAbort.current = null
        setTesting(false)
      }
    }
  }

  const reachableStatus = testing || reachable.isFetching ? 'Checking…' : testError ? 'Connection failed' : testResult ? 'Connected'
    : reachable.data ? 'Reachable · PAT required' : 'Unreachable'
  const snippet = configuration(selected, projectId, bridge, node, generated?.token)

  const status = testing || reachable.isFetching ? 'neutral' : !testError && (testResult || reachable.data) ? 'green' : 'red'
  const step = (number: number, title: string) => <span className="flex items-center gap-2.5">
    <span className="grid size-6 place-items-center rounded-full border border-border bg-surface-muted text-xs font-semibold tabular-nums">{number}</span>{title}</span>

  return <>
    <Card title="Endpoint" description="Assistants connect over Server-Sent Events. Every call is checked against the token owner’s permissions."
      actions={<Badge tone={status} dot>{reachableStatus}</Badge>}>
      <div className="flex flex-wrap items-center gap-2">
        <CopyField value={mcpUrl().href} label="MCP endpoint URL" className="min-w-[240px] flex-1" />
        <Button icon="bolt" disabled={testing || reachable.isFetching} onClick={() => void liveTest()}>
          {generated ? 'Test connection' : 'Check endpoint'}
        </Button>
      </div>
      {testError && <p className="mt-3 text-[13px] text-error" role="alert">{testError}</p>}
      <h3 className="mt-5 mb-2 text-[13px] font-semibold">{testResult ? 'Tools available to this token' : 'Tool permissions for your account'}</h3>
      {permissions.isError ? <ApiPageState error={permissions.error} loadingLabel="Loading MCP tools"
        retry={() => void permissions.refetch()} retrying={permissions.isFetching} />
        : permissions.isPending ? <LoadingRows label="Loading MCP tools" />
        : <ul className="grid gap-2 sm:grid-cols-2">{permissions.data.map(tool => {
          const available = testResult?.has(tool.name) ?? tool.available
          return <li key={tool.name} title={tool.description}
            className="flex min-w-0 items-center justify-between gap-2 rounded-md border border-border px-3 py-2">
            <span className="flex min-w-0 items-center gap-2">
              <Icon name={available ? 'done' : 'todo'} size={14} className={available ? 'text-positive' : 'text-muted-foreground'} />
              <code className="truncate text-xs">{tool.name}</code></span>
            <Badge tone={available ? 'green' : 'neutral'}>{available ? 'Available' : tool.permission}</Badge>
          </li>
        })}</ul>}
    </Card>

    <Card title={step(1, 'Personal access tokens')} description="Each token is bound to this project and inherits your roles when created." flush
      actions={<Button variant="primary" icon="plus" onClick={() => {
        clearGenerated()
        setGenerationError(undefined)
        setGenerating(true)
      }}>Generate token</Button>}>
      {tokens.isError ? <ApiPageState error={tokens.error} loadingLabel="Loading personal access tokens"
        retry={() => void tokens.refetch()} retrying={tokens.isFetching} />
        : tokens.isPending ? <LoadingRows label="Loading tokens" />
        : tokens.data.length ? <div className="overflow-x-auto"><table className="data-table" aria-label="Active personal access tokens">
          <thead><tr><th scope="col">Name</th><th scope="col">Created</th><th scope="col">Last used</th>
            <th scope="col">Expires</th><th scope="col"><span className="sr-only">Action</span></th></tr></thead>
          <tbody>{tokens.data.map(token => <tr key={token.id}>
            <th scope="row"><span className="flex items-center gap-2.5"><Icon name="key" size={14} className="text-muted-foreground" />
              <span className="grid"><span className="font-medium">{token.name}</span><code className="text-[11px] text-muted-foreground">{token.tokenPrefix}…</code></span></span></th>
            <td className="whitespace-nowrap text-muted-foreground">{timestamp(token.createdAt)}</td>
            <td className="whitespace-nowrap text-muted-foreground">{timestamp(token.lastUsedAt)}</td>
            <td className="whitespace-nowrap text-muted-foreground">{timestamp(token.expiresAt)}</td>
            <td className="text-right"><Button size="sm" variant="danger" aria-label={`Revoke ${token.name}`} onClick={() => { revoke.reset(); setRevoking(token) }}>Revoke</Button></td>
          </tr>)}</tbody>
        </table></div> : <EmptyState icon="key" title="No active tokens">Generate a token to connect an assistant to this project.</EmptyState>}
    </Card>

    <Card title={step(2, 'Configure your client')}
      description={generated ? 'This configuration contains your new token. Keep the file private.' : 'Generate a token to fill in the configuration for this project.'}
      actions={generated && <Button size="sm" onClick={clearGenerated}>Clear token from screen</Button>}>
      <div className="inspector-tabs mb-4" role="group" aria-label="MCP clients">
        {clients.map(option => <button key={option.id} type="button" aria-pressed={selected === option.id}
          className="text-[13px] font-medium text-muted-foreground aria-pressed:text-foreground aria-pressed:shadow-[inset_0_-2px_0_var(--ink)]"
          onClick={() => { setSelected(option.id); setCopyStatus('') }}>{option.label}</button>)}
      </div>
      <p className="mb-3 text-[13px] leading-relaxed text-muted-foreground">{instructions[selected]}</p>
      {selected === 'claude' && <div className="mb-3 grid gap-3 sm:grid-cols-2">
        <label className="grid gap-1.5 text-[13px] font-medium">Node executable<input className="h-9 px-3" value={node} onChange={event => setNode(event.target.value)} placeholder="/absolute/path/to/node" /></label>
        <label className="grid gap-1.5 text-[13px] font-medium">Bridge script<input className="h-9 px-3" value={bridge} onChange={event => setBridge(event.target.value)} placeholder="/absolute/path/to/mcp-bridge.mjs" /></label>
      </div>}
      <div className="relative">
        <pre className="max-h-[360px] overflow-auto rounded-lg border border-border bg-surface-muted px-4 py-3 pr-28 text-xs leading-relaxed"><code>{snippet}</code></pre>
        <Button size="sm" icon="copy" className="absolute top-2 right-2" onClick={() => void copy(snippet)}>Copy</Button>
      </div>
      <span role="status" className="mt-2 block text-xs text-muted-foreground">{!generating && copyStatus}</span>
    </Card>

    <Card title={step(3, 'Test the connection')} description="With a freshly generated token on screen, run a live test to list the tools the assistant will see."
      footer={<><span>{testResult ? `${testResult.size} tools reachable with this token.` : generated ? 'Ready to test.' : 'Generate a token first.'}</span>
        <Button icon="bolt" disabled={!generated || testing} onClick={() => void liveTest()}>{testing ? 'Testing…' : 'Run live test'}</Button></>} />

    {generating && <Dialog title={generated ? 'Token generated' : 'Generate New Token'}
      onClose={() => { if (!pending) { setGenerating(false); setCopyStatus('') } }}>
      {generated ? <>
        <div className="dialog-body"><p>Copy this token or a client configuration before leaving this page. Koonj only reveals the secret when it is created.</p>
          <code className="mcp-secret block rounded-md border border-border bg-surface-muted p-3 text-xs">{generated.token}</code><span role="status">{copyStatus}</span></div>
        <div className="dialog-footer">
          <Button icon="files" disabled={secretCopied} onClick={() => void copy(generated.token, true)}>{secretCopied ? 'Copied' : 'Copy token'}</Button>
          <Button variant="primary" onClick={() => { setGenerating(false); setCopyStatus('') }}>Done</Button>
        </div>
      </> : <form onSubmit={event => void generate(event)}>
        <div className="dialog-body">
          <label>Name<input name="name" maxLength={120} required /></label>
          <label>Expiration (optional, local time)<input name="expiresAt" type="datetime-local" /></label>
          {generationError && <p className="ops-error" role="alert">{generationError}</p>}
        </div>
        <div className="dialog-footer">
          <Button onClick={() => setGenerating(false)} disabled={pending}>Cancel</Button>
          <Button type="submit" variant="primary" disabled={pending}>{pending ? 'Generating…' : 'Generate token'}</Button>
        </div>
      </form>}
    </Dialog>}

    {revoking && <Dialog title="Revoke token" onClose={() => { if (!revoke.isPending) setRevoking(undefined) }}>
      <div className="dialog-body"><p>Revoke {revoking.name}? Clients using this token will lose access.</p>
        {revoke.isError && <p className="ops-error" role="alert">{revoke.error.message}</p>}
      </div>
      <div className="dialog-footer"><Button onClick={() => setRevoking(undefined)} disabled={revoke.isPending}>Cancel</Button>
        <Button variant="danger" onClick={() => revoke.mutate(revoking.id)} disabled={revoke.isPending}>Revoke token</Button>
      </div>
    </Dialog>}
  </>
}
