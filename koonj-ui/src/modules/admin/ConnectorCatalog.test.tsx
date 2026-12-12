import { describe, expect, it } from 'vitest'
import { renderToStaticMarkup } from 'react-dom/server'
import type { AvailableConnectorDTO, InstalledConnectorDTO } from '../../api/types'
import { ConnectorList, compareVersions, mergeConnectors } from './ConnectorCatalog'

function entry(id: string, version: string, overrides: Partial<AvailableConnectorDTO> = {}): AvailableConnectorDTO {
  return { id, version, apiVersion: '1.1', displayName: id.toUpperCase(), sha256: 'f'.repeat(64), sizeBytes: 2048,
    signerKeyId: 'release', compatible: true, installed: false, descriptor: null,
    downloadUrl: `https://github.com/o/r/releases/download/v${version}/${id}-${version}.connector.zip`, ...overrides }
}

function installed(id: string, version: string, overrides: Partial<InstalledConnectorDTO> = {}): InstalledConnectorDTO {
  return { id, version, apiVersion: '1.1', displayName: id.toUpperCase(), source: 'CATALOG', sha256: 'a'.repeat(64),
    sizeBytes: 1024, signerKeyId: 'release', installedBy: 'admin', installedAt: '2026-12-01T00:00:00Z', builtIn: false,
    inUse: false, descriptor: { capabilities: { kind: 'OBJECT' }, presets: [] } as unknown as InstalledConnectorDTO['descriptor'],
    ...overrides }
}

const render = (rows: ReturnType<typeof mergeConnectors>) =>
  renderToStaticMarkup(<ConnectorList rows={rows} onInstall={() => {}} onRemove={() => {}} />)

describe('connector list', () => {
  it('orders versions by semantic-version rules', () => {
    expect(['1.0.0', '1.10.0', '1.0.0-rc.10', '1.9.0', '1.0.0-rc.9'].sort(compareVersions))
      .toEqual(['1.0.0-rc.9', '1.0.0-rc.10', '1.0.0', '1.9.0', '1.10.0'])
  })

  it('merges installed and catalog connectors into one row each, installed first', () => {
    const rows = mergeConnectors(
      [installed('s3', '1.0.0'), installed('local', '0.1.0', { builtIn: true, source: 'BUILT_IN' })],
      [entry('s3', '1.0.0', { installed: true }), entry('s3', '1.1.0'), entry('s3', '2.0.0', { compatible: false }),
        entry('gcs', '0.1.0'), entry('azure', '0.1.0')])
    expect(rows.map(row => row.id)).toEqual(['local', 's3', 'azure', 'gcs'])
    expect(rows.find(row => row.id === 's3')?.offer?.version).toBe('1.1.0')
    expect(rows.find(row => row.id === 'gcs')?.offer?.version).toBe('0.1.0')
    expect(rows.find(row => row.id === 'local')?.offer).toBeUndefined()
  })

  it('offers Upgrade and Remove for installed connectors, Install and Download for the rest', () => {
    const html = render(mergeConnectors(
      [installed('s3', '1.0.0', { inUse: true })],
      [entry('s3', '1.0.0', { installed: true }), entry('s3', '1.1.0'), entry('gcs', '0.1.0'),
        entry('gcs', '0.0.9', { downloadUrl: 'http://insecure.example/gcs.zip' })]))
    expect(html).toContain('Upgrade to 1.1.0')
    expect(html).toContain('>Remove<')
    expect(html).toContain('In use')
    expect(html).toContain('Not installed')
    expect(html).toContain('Install 0.1.0')
    expect(html).toContain('href="https://github.com/o/r/releases/download/v0.1.0/gcs-0.1.0.connector.zip"')
    expect(html).toContain('rel="noopener noreferrer"')
    expect(html).not.toContain('insecure.example')
    // Connectors with a brand mark show it; others keep the default icon.
    expect(html).toContain('aria-label="Google Cloud Storage"')
    expect(html).toContain('aria-label="Amazon S3"')
  })

  it('keeps built-in connectors and connectors this Koonj cannot run without the wrong buttons', () => {
    const html = render(mergeConnectors(
      [installed('local', '0.1.0', { builtIn: true, source: 'BUILT_IN' })],
      [entry('nfs4', '2.0.0', { compatible: false })]))
    expect(html).toContain('Built in')
    expect(html).not.toContain('>Remove<')
    expect(html).toContain('Needs a newer Koonj')
    expect(html).not.toContain('Install 2.0.0')
  })
})
