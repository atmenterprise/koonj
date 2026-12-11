import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import type { AvailableConnectorDTO } from '../../api/types'
import { ConnectorCatalogList, compareVersions, groupCatalog } from './ConnectorCatalog'

function entry(version: string, overrides: Partial<AvailableConnectorDTO> = {}): AvailableConnectorDTO {
  return { id: 's3', version, apiVersion: '1.1', displayName: 'S3 object storage', sha256: 'f'.repeat(64), sizeBytes: 2048,
    signerKeyId: 'release', compatible: true, installed: false, descriptor: null,
    downloadUrl: `https://github.com/o/r/releases/download/v${version}/s3-${version}.connector.zip`, ...overrides }
}

describe('connector catalog', () => {
  it('orders versions by semantic-version rules', () => {
    expect(['1.0.0', '1.10.0', '1.0.0-rc.10', '1.9.0', '1.0.0-rc.9'].sort(compareVersions))
      .toEqual(['1.0.0-rc.9', '1.0.0-rc.10', '1.0.0', '1.9.0', '1.10.0'])
    expect(groupCatalog([entry('1.9.0'), entry('1.10.0')])[0].versions.map(item => item.version)).toEqual(['1.10.0', '1.9.0'])
  })

  it('links every version to its release asset and offers install only for missing compatible versions', () => {
    const html = renderToStaticMarkup(<ConnectorCatalogList onInstall={() => {}} empty="none" entries={[
      entry('1.0.0', { installed: true }), entry('1.1.0'), entry('2.0.0', { compatible: false }),
      entry('0.9.0', { downloadUrl: 'http://insecure.example/s3.zip' })]} />)
    expect(html.match(/href="https:\/\/github\.com[^"]+"/g)).toHaveLength(3)
    expect(html).not.toContain('insecure.example')
    expect(html).toContain('rel="noopener noreferrer"')
    expect(html.match(/>Install</g)).toHaveLength(2)
    expect(html).toContain('Needs a newer Koonj')
  })

  it('offers downloads without install for project users', () => {
    const html = renderToStaticMarkup(<ConnectorCatalogList empty="none" entries={[entry('1.0.0')]} />)
    expect(html).toContain('Download')
    expect(html).not.toContain('>Install<')
  })
})
