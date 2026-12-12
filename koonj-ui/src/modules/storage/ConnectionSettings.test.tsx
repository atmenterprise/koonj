import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { WorkspacePermissions } from '../../auth/WorkspacePermissions'
import { ActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { ConnectionSettings } from './ConnectionSettings'
import { matchesChoice, storageChoices } from './StoragePicker'
import { connectorsFixture, s3ConnectionFixture } from './connectionFixtures'

export function renderConnectionSettings(connection?: typeof s3ConnectionFixture) {
  const cache = new QueryClient()
  cache.setQueryData(['connectors', { enabledOnly: false }], connectorsFixture)
  cache.setQueryData(['storage-auth-options'], { awsDefaultChainAllowed: false, encryptedCredentialsAvailable: true })
  cache.setQueryData(['permissions', 'me'], ['STORAGE_MANAGE', 'CONNECTOR_ENABLE'])
  return renderToStaticMarkup(<QueryClientProvider client={cache}><ActivityNotifications><WorkspacePermissions>
    <ConnectionSettings connection={connection} onClose={() => {}} />
  </WorkspacePermissions></ActivityNotifications></QueryClientProvider>)
}

describe('add storage connection', () => {
  it('offers every preset as a storage type people can search', () => {
    const choices = storageChoices(connectorsFixture)
    expect(choices).toHaveLength(9)
    expect(choices.filter(choice => matchesChoice(choice, 'nfs')).map(choice => choice.preset.id)).toEqual(['nfs'])
    expect(choices.filter(choice => matchesChoice(choice, 's3')).map(choice => choice.preset.id))
      .toEqual(['aws', 'minio', 'custom'])
  })

  it('starts by choosing the kind of storage, grouped, with brand marks only where they belong', () => {
    const html = renderConnectionSettings()
    expect(html).toContain('Cloud and object storage')
    expect(html).toContain('File systems and network shares')
    expect(html).toContain('Installed, not enabled in this project')
    expect(html).toContain('Not enabled')
    expect(html).toContain('Search storage types')
    // Amazon S3 has the S3 mark; MinIO, on the same connector, does not.
    expect(html.match(/aria-label="Amazon S3"/g)).toHaveLength(1)
    expect(html).toContain('aria-label="Google Cloud Storage"')
    expect(html).not.toContain('name="location"')
  })

  it('opens an existing connection at its settings, with optional options under Advanced', () => {
    const html = renderConnectionSettings(s3ConnectionFixture)
    expect(html).toContain('Change')
    expect(html).toMatch(/checked="" value="TARGET"/)
    expect(html).toContain('Advanced settings')
    expect(html).toMatch(/<details[^>]*open=""[\s\S]*name="option.prefix"/)
    expect(html).toContain('Save changes')
    expect(html).not.toContain('>Back<')
  })
})
