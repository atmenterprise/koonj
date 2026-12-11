import { expect, it } from 'vitest'
import type { ConnectorDescriptorDTO } from '../../api/types'
import { availableAuthModes, connectorIdentities, sameStorageSettings } from './storageAuthentication'

function descriptor(id: string, identityModes: string[], credentialKinds: string[]): ConnectorDescriptorDTO {
  return { id, version: '1.0.0', apiVersion: '1.1', displayName: id, icon: 'cloud', presets: [],
    capabilities: { kind: 'OBJECT', archiveSource: false, archiveTarget: true, stub: 'NONE', coldTiers: true,
      capacity: false, resumableWrites: false },
    options: { properties: {} }, identityModes,
    credentialKinds: credentialKinds.map(kind => ({ id: kind, displayName: kind, fields: { properties: {} } })) }
}

const options = { awsDefaultChainAllowed: false, encryptedCredentialsAvailable: true,
  identityModes: { 'gcp-adc': false, 'azure-default-credential': true, anonymous: true } }

it('offers AWS modes only for Amazon S3 and Secrets Manager only for S3', () => {
  const s3 = descriptor('s3', ['aws-default-chain'], ['access-keys'])
  expect(availableAuthModes(s3, 'aws', options)).toEqual(['AWS_ASSUME_ROLE', 'ENCRYPTED_CREDENTIALS', 'SECRET_REF'])
  expect(availableAuthModes(s3, 'minio', options)).toEqual(['ENCRYPTED_CREDENTIALS', 'SECRET_REF'])
  expect(availableAuthModes(s3, 'aws', { ...options, awsDefaultChainAllowed: true })[0]).toBe('AWS_DEFAULT_CHAIN')
  expect(availableAuthModes(descriptor('local', ['host'], []), 'nfs', options)).toEqual(['HOST_IDENTITY'])
})

it('offers server identities only when the deployment allows them', () => {
  const gcs = descriptor('gcs', ['gcp-adc', 'anonymous'], ['service-account'])
  expect(connectorIdentities(gcs, options)).toEqual(['anonymous'])
  expect(availableAuthModes(gcs, 'default', options)).toEqual(['ENCRYPTED_CREDENTIALS', 'CONNECTOR_IDENTITY'])
  const azure = descriptor('azure-blob', ['azure-default-credential'], ['shared-key', 'sas'])
  expect(connectorIdentities(azure, options)).toEqual(['azure-default-credential'])
  expect(connectorIdentities(azure, { ...options, identityModes: {} })).toEqual([])
})

it('treats a credential-only change as a rotation and an option change as an update', () => {
  const saved = { id: 'c', name: 'Archive', connectorId: 's3', preset: 'minio', presetName: 'MinIO', storageKind: 'OBJECT',
    providerType: 'MINIO', role: 'TARGET', active: true, basePathOrBucket: 'archive', endpointUrl: 'https://minio.test',
    options: { region: 'eu-west-2', pathStyle: true }, authMode: 'ENCRYPTED_CREDENTIALS', identityMode: null,
    credentialKind: 'access-keys', secretRef: null, awsRoleArn: null, awsExternalId: null, region: 'eu-west-2',
    objectPrefix: null, pathStyleAccessEnabled: true, createdAt: '', updatedAt: '' } as const
  const payload = { name: 'Archive', connectorId: 's3', preset: 'minio', role: 'TARGET' as const, active: true,
    basePathOrBucket: 'archive', endpointUrl: 'https://minio.test', options: { region: 'eu-west-2', pathStyle: true },
    authMode: 'ENCRYPTED_CREDENTIALS' as const }
  expect(sameStorageSettings(payload, saved)).toBe(true)
  expect(sameStorageSettings({ ...payload, options: { region: 'us-east-1', pathStyle: true } }, saved)).toBe(false)
  expect(sameStorageSettings({ ...payload, preset: 'custom' }, saved)).toBe(false)
})
