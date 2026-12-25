import { renderToStaticMarkup } from 'react-dom/server'
import { expect, it } from 'vitest'
import { fileStateLabel, isPacked } from '../../api/mappers'
import type { CatalogLocationDTO, FileMetadataDTO } from '../../api/types'
import { CompressionOptions } from './ArchiveOptions'
import { planTransfers } from './transferSelection'

const local: CatalogLocationDTO = { id: 'local', name: 'Local', connectorId: 'local', preset: 'local', presetName: 'Local folder',
  storageKind: 'MOUNTED', providerType: 'LOCAL', bucket: null, role: 'BOTH', active: true }
const bucket: CatalogLocationDTO = { ...local, id: 's3', connectorId: 's3', storageKind: 'OBJECT', providerType: 'AWS_S3', bucket: 'archive' }
const file = (relativePath: string, overrides: Partial<FileMetadataDTO> = {}): FileMetadataDTO => ({ id: relativePath, relativePath,
  fileName: relativePath.split('/').at(-1)!, connectionId: 'local', entryType: 'FILE', symlinkTarget: null, targetConnectionId: null,
  s3Key: null, sizeBytes: 10, checksumSha256: null, storageState: 'LOCAL_ONLY', s3StorageClass: null, lastModifiedAt: null,
  lastAccessedAt: null, archivedAt: null, errorMessage: null, ...overrides })
const link = file('docs/2019.zip', { entryType: 'SYMLINK', symlinkTarget: 'koonj-ref://docs/2019.zip', targetConnectionId: 's3',
  s3Key: 'docs/2019.zip', storageState: 'ARCHIVED_SYMLINK', compression: 'ZIP' })

it('labels compressed archives and originals archived inside them', () => {
  const original = file('docs/2019/a.txt', { s3Key: 'docs/2019.zip', storageState: 'ARCHIVED_COPY', compression: 'ZIP' })
  expect(isPacked(link)).toBe(true)
  expect(fileStateLabel(link)).toBe('Zipped · Archived')
  expect(isPacked(original)).toBe(false)
  expect(fileStateLabel(original)).toBe('Zipped · Archived · Copy')
  expect(fileStateLabel(file('a'))).toBe('Local')
})

it('offers extraction only for compressed archives, from either side', () => {
  expect(planTransfers(local, [local, bucket], [link], [], []).recall[0].packedCount).toBe(1)
  expect(planTransfers(bucket, [local, bucket], [{ ...link, connectionId: 's3', entryType: 'FILE', symlinkTarget: null }], [], [])
    .recall[0].packedCount).toBe(1)
  expect(planTransfers(local, [local, bucket], [{ ...link, compression: null }], [], []).recall[0].packedCount).toBe(0)
})

it('recognizes selections that are mostly compressed already, by size', () => {
  const files = [file('a.txt'), file('b.txt'), file('film.mp4', { sizeBytes: 1000 })]
  expect(planTransfers(local, [local, bucket], files, [], []).archive?.barelyCompressible).toBe(true)
  expect(planTransfers(local, [local, bucket], files.slice(0, 2), [], []).archive?.barelyCompressible).toBe(false)
})

it('explains the compressed name and purge, and refuses the storage root', () => {
  const render = (paths: string[], mode: 'COPY' | 'PURGE') => renderToStaticMarkup(<CompressionOptions value="TAR_GZ" onChange={() => {}}
    mode={mode} paths={paths} barelyCompressible />)
  expect(render(['docs/2019/'], 'PURGE')).toContain('docs/2019.tar.gz')
  expect(render(['docs/2019/'], 'PURGE')).toContain('originals are removed')
  expect(render(['docs/2019/'], 'COPY')).not.toContain('originals are removed')
  expect(render([''], 'COPY')).toContain('storage root cannot be compressed')
})
