import type { ConnectorDescriptorDTO, ProjectConnectorDTO, StorageConnectionDTO } from '../../api/types'

const schema = (properties: Record<string, object>, required: string[] = []) => ({ type: 'object', properties, required })

function descriptor(id: string, displayName: string, kind: 'OBJECT' | 'MOUNTED',
  presets: [string, string, string][], options = schema({})): ConnectorDescriptorDTO {
  return {
    id, displayName, version: '0.1.0', apiVersion: '1.1', icon: 'cloud',
    presets: presets.map(([presetId, name, icon]) => ({ id: presetId, displayName: name, icon, defaults: {} })),
    capabilities: { kind, archiveSource: kind === 'MOUNTED', archiveTarget: true, stub: 'NONE', coldTiers: kind === 'OBJECT' },
    options,
    credentialKinds: kind === 'OBJECT' ? [{ id: 'keys', displayName: 'Access keys', fields: schema({
      accessKeyId: { type: 'string', title: 'Access key ID' },
      secretAccessKey: { type: 'string', title: 'Secret access key', writeOnly: true },
    }, ['accessKeyId', 'secretAccessKey']) }] : [],
    identityModes: [],
  } as unknown as ConnectorDescriptorDTO
}

function connector(item: ConnectorDescriptorDTO, enabled = true, builtIn = false): ProjectConnectorDTO {
  return { id: item.id, version: '0.1.0', displayName: item.displayName, builtIn, enabled, pinnedVersion: null,
    versions: ['0.1.0'], descriptor: item }
}

export const connectorsFixture: ProjectConnectorDTO[] = [
  connector(descriptor('s3', 'S3 object storage', 'OBJECT', [['aws', 'Amazon S3', 'cloud'], ['minio', 'MinIO', 'server'],
    ['custom', 'Other S3-compatible', 'cloud-cog']], schema({
    region: { type: 'string', title: 'Region', description: 'Such as eu-west-2.' },
    prefix: { type: 'string', title: 'Object prefix' },
    pathStyle: { type: 'boolean', title: 'Path-style access' },
  }, ['region']))),
  connector(descriptor('gcs', 'Google Cloud Storage', 'OBJECT', [['gcs', 'Google Cloud Storage', 'cloud']])),
  connector(descriptor('local', 'Local filesystem', 'MOUNTED', [['local', 'Local directory', 'hard-drive'],
    ['nas', 'NAS mount', 'server'], ['nfs', 'NFS mount', 'server']]), true, true),
  connector(descriptor('azure-blob', 'Azure Blob Storage', 'OBJECT', [['blob', 'Azure Blob Storage', 'cloud'],
    ['adls-gen2', 'Azure Data Lake Storage Gen2', 'folder-tree']]), false),
]

export const s3ConnectionFixture = {
  id: 'c-1', name: 'Finance archive', role: 'TARGET', active: true, connectorId: 's3', preset: 'aws', presetName: 'Amazon S3',
  storageKind: 'OBJECT', providerType: 'S3', basePathOrBucket: 'finance-archive', endpointUrl: null, region: 'eu-west-2',
  options: { region: 'eu-west-2', prefix: 'koonj/' }, authMode: 'ENCRYPTED_CREDENTIALS', credentialKind: 'keys',
} as unknown as StorageConnectionDTO
