import type { AuthOptions, ConnectorDescriptorDTO, CreateConnectionRequest, OptionValue, StorageAuthMode,
  StorageConnectionDTO } from '../../api/types'

export const authModes: Record<StorageAuthMode, string> = {
  HOST_IDENTITY: 'Host filesystem identity',
  AWS_DEFAULT_CHAIN: 'AWS workload identity',
  AWS_ASSUME_ROLE: 'Assume AWS IAM role',
  SECRET_REF: 'AWS Secrets Manager',
  ENCRYPTED_CREDENTIALS: 'Encrypted credentials',
  CONNECTOR_IDENTITY: 'Server identity',
  MIGRATION_REQUIRED: 'Migration required',
}

/** Names for identity modes that connectors declare. Unknown modes show their id. */
export const identityModes: Record<string, string> = {
  'azure-default-credential': 'Azure workload identity',
  'gcp-adc': 'Google Application Default Credentials',
  anonymous: 'Anonymous access (public data only)',
}

/** Identity modes handled by an authentication mode of their own. */
const dedicatedIdentities = new Set(['host', 'aws-default-chain'])

export type SelectableAuthMode = Exclude<StorageAuthMode, 'MIGRATION_REQUIRED'>

/** Server identities this connector declares that the deployment allows. */
export function connectorIdentities(descriptor: ConnectorDescriptorDTO, options?: AuthOptions) {
  return descriptor.identityModes.filter(mode => !dedicatedIdentities.has(mode)
    && (options?.identityModes?.[mode] ?? mode === 'anonymous'))
}

/** The authentication modes a connector and preset support, in the order to offer them. */
export function availableAuthModes(descriptor: ConnectorDescriptorDTO, preset: string, options?: AuthOptions): SelectableAuthMode[] {
  const modes: SelectableAuthMode[] = []
  const s3 = descriptor.id === 's3'
  if (descriptor.identityModes.includes('host')) modes.push('HOST_IDENTITY')
  if (s3 && preset === 'aws') {
    if (options?.awsDefaultChainAllowed ?? true) modes.push('AWS_DEFAULT_CHAIN')
    modes.push('AWS_ASSUME_ROLE')
  }
  const stored: SelectableAuthMode[] = []
  if (descriptor.credentialKinds.length) stored.push('ENCRYPTED_CREDENTIALS')
  // Secrets Manager references hold S3 access keys.
  if (s3) stored.push('SECRET_REF')
  modes.push(...(options?.encryptedCredentialsAvailable ? stored : stored.reverse()))
  if (connectorIdentities(descriptor, options).length) modes.push('CONNECTOR_IDENTITY')
  return modes
}

function sameOptions(left: Record<string, OptionValue> | undefined, right: Record<string, OptionValue>) {
  const a = left ?? {}
  const keys = new Set([...Object.keys(a), ...Object.keys(right)])
  return [...keys].every(key => String(a[key] ?? '') === String(right[key] ?? ''))
}

/** Whether a form leaves the saved connection unchanged, so only its credentials are being replaced. */
export function sameStorageSettings(payload: CreateConnectionRequest, saved: StorageConnectionDTO) {
  return payload.name === saved.name && payload.connectorId === saved.connectorId && payload.preset === saved.preset
    && payload.role === saved.role && payload.basePathOrBucket === saved.basePathOrBucket
    && (payload.endpointUrl ?? null) === saved.endpointUrl && payload.active === saved.active
    && sameOptions(payload.options, saved.options) && payload.authMode === saved.authMode
    && (payload.identityMode ?? null) === saved.identityMode && (payload.secretRef ?? null) === saved.secretRef
    && (payload.awsRoleArn ?? null) === saved.awsRoleArn
}
