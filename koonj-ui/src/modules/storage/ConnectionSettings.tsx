import { useState, type FormEvent } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { invalidateConnections } from '../../api/hooks/mutations'
import { useConnectors } from '../../api/hooks/queries'
import { connectionService } from '../../api/services/connectionService'
import { storageRoles, type ConfigSchemaDTO, type ConnectorDescriptorDTO, type CreateConnectionRequest,
  type OptionValue, type SchemaProperty, type StorageConnectionDTO, type StorageRole, type StorageAuthMode,
  type ConnectionHealthDTO } from '../../api/types'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Dialog } from '../../shared/ui/feedback'
import { Button } from '../../shared/ui/primitives'
import { roles } from './StorageConnectivity'
import { authModes, availableAuthModes, connectorIdentities, identityModes, sameStorageSettings,
  type SelectableAuthMode } from './storageAuthentication'

/** Legacy S3 connections with a custom endpoint were saved as Amazon S3; they move to the custom preset. */
function initialPreset(connection?: StorageConnectionDTO) {
  if (connection?.authMode === 'MIGRATION_REQUIRED' && connection.connectorId === 's3'
    && connection.preset === 'aws' && connection.endpointUrl) return 'custom'
  return connection?.preset ?? undefined
}

function locationLabel(descriptor: ConnectorDescriptorDTO) {
  if (descriptor.capabilities.kind === 'OBJECT') return descriptor.id === 'azure-blob' ? 'Container' : 'Bucket'
  return descriptor.id === 'smb' ? 'Absolute mount path or Windows UNC share' : 'Absolute root path'
}

/** Whether the endpoint field applies, and whether it must be filled in. */
function endpointField(descriptor: ConnectorDescriptorDTO, preset: string) {
  if (descriptor.capabilities.kind !== 'OBJECT') return undefined
  if (descriptor.id === 's3') return preset === 'aws' ? undefined : { required: true }
  return { required: false }
}

/** JSON Schema patterns are anchored; the HTML pattern attribute anchors on its own. */
function htmlPattern(pattern?: string) {
  return pattern?.replace(/^\^\(\?:(.*)\)\$$/, '$1')
}

/** A text or number input, select or checkbox for one schema property. */
function SchemaField({ name, property, required, value, prefix, secret }: {
  name: string; property: SchemaProperty; required: boolean; value?: OptionValue; prefix: string; secret?: boolean
}) {
  const field = prefix + name
  const hint = property.description && <small>{property.description}</small>
  if (property.type === 'boolean') {
    return <label className="connection-form-wide check-label">
      <input name={field} type="checkbox" defaultChecked={value === true || value === 'true'} />{property.title}{hint}
    </label>
  }
  if (property.enum) {
    return <label>{property.title}<select name={field} required={required} defaultValue={value === undefined ? '' : String(value)}>
      {!required && <option value="">Provider default</option>}
      {property.enum.map(item => <option key={item} value={item}>{item}</option>)}
    </select>{hint}</label>
  }
  const writeOnly = secret || property.writeOnly
  const wide = !writeOnly && (property.maxLength ?? 0) > 1024
  return <label className={wide ? 'connection-form-wide' : undefined}>
    {property.title}
    <input name={field} required={required} autoComplete={writeOnly ? 'new-password' : 'off'}
      type={writeOnly ? 'password' : property.type === 'integer' ? 'number' : 'text'}
      min={property.minimum} max={property.maximum} maxLength={property.maxLength} pattern={htmlPattern(property.pattern)}
      defaultValue={writeOnly || value === undefined ? undefined : String(value)}
      placeholder={!writeOnly && property.default !== undefined ? String(property.default) : undefined} />
    {hint}
  </label>
}

/** Reads a schema's values from the form. Blank text fields are left out so the connector's defaults apply. */
function readSchema(form: FormData, schema: ConfigSchemaDTO, prefix: string) {
  const values: Record<string, OptionValue> = {}
  for (const [name, property] of Object.entries(schema.properties)) {
    if (property.type === 'boolean') {
      values[name] = form.has(prefix + name)
      continue
    }
    const text = String(form.get(prefix + name) ?? '').trim()
    if (!text) continue
    values[name] = property.type === 'integer' ? Number(text) : text
  }
  return values
}

export function ConnectionSettings({ connection, onClose }: { connection?: StorageConnectionDTO; onClose: () => void }) {
  const connectors = useConnectors()
  const options = useQuery({
    queryKey: ['storage-auth-options'],
    queryFn: ({ signal }) => connectionService.getAuthOptions(signal),
  })
  // Enabled connectors can back new connections; an existing connection keeps showing its own.
  const usable = (connectors.data ?? []).filter(item => item.enabled || item.id === connection?.connectorId)
  const [connectorId, setConnectorId] = useState(connection?.connectorId ?? undefined)
  const [presetId, setPresetId] = useState(initialPreset(connection))
  const [selectedMode, setSelectedMode] = useState<StorageAuthMode | undefined>(connection?.authMode)
  const [selectedKind, setSelectedKind] = useState(connection?.credentialKind ?? undefined)
  const [roleArn, setRoleArn] = useState(connection?.awsRoleArn ?? '')
  const externalId = useMutation({ mutationFn: connectionService.getAwsExternalId })
  const [saved, setSaved] = useState(connection)
  const [pending, setPending] = useState<'save' | 'test'>()
  const [health, setHealth] = useState<ConnectionHealthDTO>()
  const [feedback, setFeedback] = useState<{ error: boolean; message: string }>()
  const client = useQueryClient()

  const connector = usable.find(item => item.id === connectorId) ?? usable.find(item => item.id === 'local') ?? usable[0]
  const descriptor = connector?.descriptor
  const preset = descriptor?.presets.find(item => item.id === presetId) ?? descriptor?.presets[0]
  const modes: SelectableAuthMode[] = descriptor && preset ? availableAuthModes(descriptor, preset.id, options.data) : []
  const authMode = modes.find(mode => mode === selectedMode) ?? modes[0]
  const identities = descriptor ? connectorIdentities(descriptor, options.data) : []
  const kind = descriptor?.credentialKinds.find(item => item.id === selectedKind) ?? descriptor?.credentialKinds[0]
  const encrypted = authMode === 'ENCRYPTED_CREDENTIALS'
  const encryptionDisabled = encrypted && options.data?.encryptedCredentialsAvailable !== true
  const keepsCredentials = saved?.authMode === 'ENCRYPTED_CREDENTIALS' && saved.connectorId === connector?.id
    && saved.credentialKind === kind?.id
  const displayedExternalId = externalId.variables === roleArn.trim()
    ? externalId.data?.externalId
    : connection?.awsRoleArn === roleArn.trim() ? connection?.awsExternalId : undefined
  const fieldsDisabled = pending !== undefined
  const endpoint = descriptor && preset ? endpointField(descriptor, preset.id) : undefined
  const sameTarget = !!saved && saved.connectorId === connector?.id && saved.preset === preset?.id
  const optionValue = (name: string) => (sameTarget ? saved.options[name] : undefined) ?? preset?.defaults[name]
    ?? descriptor?.options.properties[name]?.default
  const title = saved ? 'Edit storage connection' : 'Add storage connection'

  if (!connectors.data) {
    return <Dialog title={title} className="centered-form-dialog connection-dialog" onClose={onClose}>
      <div className="dialog-body"><ApiPageState loadingLabel="Loading storage connectors" error={connectors.error ?? undefined}
        retry={() => void connectors.refetch()} retrying={connectors.isFetching} /></div>
    </Dialog>
  }

  function readSettings(element: HTMLFormElement): CreateConnectionRequest {
    if (!connector || !descriptor || !preset || !authMode) throw new Error('Select a storage connector.')
    const form = new FormData(element)
    const value = (field: string) => String(form.get(field) ?? '').trim()
    let credentials: CreateConnectionRequest['credentials']
    if (encrypted && kind) {
      const fields = Object.fromEntries(Object.entries(readSchema(form, kind.fields, 'credential.'))
        .filter(([, item]) => typeof item !== 'boolean').map(([name, item]) => [name, String(item)]))
      if (Object.keys(fields).length) {
        const missing = (kind.fields.required ?? []).filter(name => !fields[name])
        if (missing.length) {
          throw new Error(`Enter ${missing.map(name => kind.fields.properties[name]?.title ?? name).join(', ')}.`)
        }
        credentials = { kind: kind.id, fields }
      }
    }
    return {
      credentials,
      name: value('name'), connectorId: connector.id, preset: preset.id, role: value('role') as StorageRole,
      basePathOrBucket: value('location'), endpointUrl: endpoint ? value('endpoint') || null : null,
      options: readSchema(form, descriptor.options, 'option.'), active: form.has('active'),
      authMode,
      identityMode: authMode === 'CONNECTOR_IDENTITY' ? value('identityMode') || undefined : undefined,
      secretRef: authMode === 'SECRET_REF' ? value('secretRef') || undefined : undefined,
      awsRoleArn: authMode === 'AWS_ASSUME_ROLE' ? roleArn.trim() || undefined : undefined,
    }
  }

  function clearSecrets(form: HTMLFormElement) {
    for (const element of Array.from(form.elements)) {
      if (element instanceof HTMLInputElement && element.name.startsWith('credential.')) element.value = ''
    }
  }

  async function submit(event: FormEvent<HTMLFormElement>) {
    event.preventDefault()
    if (pending || encryptionDisabled || (!saved && !health?.healthy)) return
    const form = event.currentTarget
    setFeedback(undefined)
    setPending('save')
    try {
      const payload = readSettings(form)
      const rotating = saved && payload.credentials && sameStorageSettings(payload, saved)
      const result = rotating && payload.credentials
        ? await connectionService.rotateCredential(saved.id, payload.credentials)
        : saved ? await connectionService.updateConnection(saved.id, payload)
          : await connectionService.createConnection(payload)
      clearSecrets(form)
      setSaved(result)
      setHealth(undefined)
      setFeedback({ error: false, message: rotating ? 'Storage credential rotated.' : 'Connection saved.' })
      await invalidateConnections(client)
    } catch (error) {
      setFeedback({ error: true, message: error instanceof Error ? error.message : 'Could not save the connection.' })
    } finally {
      setPending(undefined)
    }
  }

  async function test(form: HTMLFormElement) {
    if (pending || encryptionDisabled || !form.reportValidity()) return
    setFeedback(undefined)
    setHealth(undefined)
    setPending('test')
    try {
      const payload = readSettings(form)
      if (saved && !payload.credentials && sameStorageSettings(payload, saved)) {
        setHealth(await connectionService.testConnection(saved.id))
      } else {
        setHealth(await connectionService.testDraft(payload))
      }
    } catch (error) {
      setFeedback({ error: true, message: error instanceof Error ? error.message : 'Could not test the connection.' })
    } finally {
      setPending(undefined)
    }
  }

  const optionFields = Object.entries(descriptor?.options.properties ?? {})
  // Remount schema fields when the connector or preset changes, so their defaults follow the selection.
  const schemaKey = `${connector?.id}:${preset?.id}`

  return <Dialog title={title} className="centered-form-dialog connection-dialog" onClose={() => { if (!pending) onClose() }}>
    <form onSubmit={submit} onChange={() => { setHealth(undefined); setFeedback(undefined) }}>
      <div className="dialog-body">
        <fieldset className="connection-form-section" disabled={fieldsDisabled}>
          <legend>Connection details</legend>
          <div className="connection-form-grid">
            <label className="connection-form-wide">Name<input name="name" required maxLength={255} defaultValue={connection?.name} /></label>
            <label>Connector<select value={connector?.id ?? ''} onChange={event => {
              setConnectorId(event.target.value)
              setPresetId(undefined)
              setSelectedMode(undefined)
              setSelectedKind(undefined)
            }}>
              {usable.map(item => <option key={item.id} value={item.id}>{item.displayName}</option>)}
            </select></label>
            {descriptor && descriptor.presets.length > 1 && <label>Type<select value={preset?.id} onChange={event => {
              setPresetId(event.target.value)
              setSelectedMode(undefined)
            }}>
              {descriptor.presets.map(item => <option key={item.id} value={item.id}>{item.displayName}</option>)}
            </select></label>}
            <label>Role<select name="role" defaultValue={connection?.role ?? 'BOTH'}>
              {storageRoles.map(item => <option key={item} value={item}>{roles[item]}</option>)}
            </select></label>
            <label className="connection-form-wide check-label"><input name="active" type="checkbox" defaultChecked={connection?.active ?? true} />Active</label>
            {usable.length === 0 && <p className="connection-form-wide connection-form-note">
              No storage connectors are enabled for this project. Enable one in the project settings.
            </p>}
          </div>
        </fieldset>
        {descriptor && <fieldset key={schemaKey} className="connection-form-section" disabled={fieldsDisabled}>
          <legend>{descriptor.capabilities.kind === 'OBJECT' ? 'Bucket settings' : 'Mount settings'}</legend>
          <div className="connection-form-grid">
            <label className="connection-form-wide">{locationLabel(descriptor)}
              <input name="location" required defaultValue={connection?.basePathOrBucket} /></label>
            {endpoint && <label>Endpoint URL<input name="endpoint" type="url" required={endpoint.required}
              placeholder={endpoint.required ? undefined : 'Provider default'}
              defaultValue={connection?.endpointUrl ?? ''} /></label>}
            {optionFields.map(([name, property]) => <SchemaField key={name} name={name} property={property} prefix="option."
              required={descriptor.options.required?.includes(name) ?? false} value={optionValue(name)} />)}
            {preset?.id === 'nfs' && <p className="connection-form-wide connection-form-note">
              Koonj checks that this path is an NFS mount before using it, so a missing mount cannot fill the local disk.
            </p>}
          </div>
        </fieldset>}
        {descriptor && <fieldset className="connection-form-section" disabled={fieldsDisabled}>
          <legend>Authentication</legend>
          <div className="connection-form-grid">
            {modes.length > 1
              ? <label>Method<select value={authMode} onChange={event => setSelectedMode(event.target.value as StorageAuthMode)}>
                {modes.map(mode => <option key={mode} value={mode}>{authModes[mode]}</option>)}
              </select></label>
              : authMode && <p className="connection-form-note">{authModes[authMode]}</p>}
            {authMode === 'CONNECTOR_IDENTITY' && <label>Identity<select name="identityMode"
              defaultValue={connection?.identityMode ?? identities[0]}>
              {identities.map(mode => <option key={mode} value={mode}>{identityModes[mode] ?? mode}</option>)}
            </select></label>}
            {authMode === 'SECRET_REF' && <label>Secret reference<input name="secretRef" required maxLength={87}
              autoComplete="off" placeholder="aws-sm:archive-storage" defaultValue={connection?.secretRef ?? ''} />
              <small>Use the alias provisioned for this project by your secrets administrator.</small>
            </label>}
            {encrypted && kind && <>
              {descriptor.credentialKinds.length > 1 && <label>Credential type<select value={kind.id}
                onChange={event => setSelectedKind(event.target.value)}>
                {descriptor.credentialKinds.map(item => <option key={item.id} value={item.id}>{item.displayName}</option>)}
              </select></label>}
              {Object.entries(kind.fields.properties).map(([name, property]) => <SchemaField key={kind.id + name}
                name={name} property={property} prefix="credential." secret
                required={!keepsCredentials && (kind.fields.required?.includes(name) ?? false)} />)}
              {encryptionDisabled && <p className="connection-form-wide connection-form-note">
                A deployment administrator must configure a wrapping key to enable encrypted credentials.
              </p>}
              {keepsCredentials && <p className="connection-form-wide connection-form-note">
                Leave the credential fields blank to keep the saved credentials. Enter replacements to rotate them.
              </p>}
            </>}
            {authMode === 'AWS_ASSUME_ROLE' && <>
              <label className="connection-form-wide">IAM role ARN<input name="awsRoleArn" required maxLength={255}
                value={roleArn} onChange={event => { setRoleArn(event.target.value); externalId.reset() }}
                placeholder="arn:aws:iam::123456789012:role/koonj-storage" /></label>
              <Button type="button" disabled={!roleArn.trim() || externalId.isPending}
                onClick={() => externalId.mutate(roleArn.trim())}>Get external ID</Button>
              {displayedExternalId && <label className="connection-form-wide">External ID for the AWS trust policy
                <input value={displayedExternalId} readOnly />
              </label>}
              {externalId.isError && <p className="connection-feedback connection-feedback-error">{externalId.error.message}</p>}
            </>}
            {connection?.authMode === 'MIGRATION_REQUIRED' && <p className="connection-form-wide connection-form-note">
              Choose a new authentication method to restore access to this connection.
            </p>}
          </div>
        </fieldset>}
        <div className="connection-form-result" aria-live="polite">
          {feedback && <p className={feedback.error ? 'connection-feedback connection-feedback-error' : 'connection-feedback'}>
            {feedback.message}</p>}
          {health ? <p className={health.healthy ? 'connection-feedback' : 'connection-feedback connection-feedback-error'}>
            {health.message}</p> : !feedback && <p className="connection-form-note">
            {pending === 'test' ? 'Testing the connection…' : saved ? 'Test any changes before saving.'
              : 'Test the connection successfully before saving.'}</p>}
        </div>
      </div>
      <div className="dialog-footer">
        <Button type="button" disabled={fieldsDisabled} onClick={onClose}>Close</Button>
        <Button type="button" disabled={fieldsDisabled || encryptionDisabled || !descriptor} onClick={event => {
          if (event.currentTarget.form) void test(event.currentTarget.form)
        }}>{pending === 'test' ? 'Testing…' : 'Test Connection'}</Button>
        <Button type="submit" variant="primary"
          disabled={fieldsDisabled || encryptionDisabled || !descriptor || (!saved && !health?.healthy)}>
          {pending === 'save' ? 'Saving…' : 'Save connection'}</Button>
      </div>
    </form>
  </Dialog>
}
