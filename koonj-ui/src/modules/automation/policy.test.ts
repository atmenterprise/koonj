import { expect, it } from 'vitest'
import type { PolicyDefinition, PolicyPreviewDTO } from '../../api/types'
import { describeRule, previewNotes } from './policy'

const archive: PolicyDefinition = {
  operation: 'ARCHIVE', sourceConnectionId: 'nas', targetConnectionId: 's3', folder: 'shoots', categories: ['VIDEO'], minBytes: 100_000_000, maxBytes: null,
  minAgeDays: 90, maxAgeDays: null, basis: 'ACTIVITY', archiveMode: 'PURGE', storageClass: 'STANDARD', scanFirst: true,
  maxFiles: 2, maxTransferBytes: null, channelIds: [], notifyOn: [],
}
const preview: PolicyPreviewDTO = {
  matching: { fileCount: 5, sizeBytes: 5000 }, mostPerRun: { fileCount: 2, sizeBytes: 5000 }, firstBatch: { fileCount: 2, sizeBytes: 3000 },
  blocked: { fileCount: 1, sizeBytes: 100 }, samples: [], nextRuns: [], lastScannedAt: '2026-12-01T02:00:00Z', accessTimes: null,
}

it('describes rules in words', () => {
  expect(describeRule(archive)).toBe('Unused for 90 days · Video · 100 MB or more · in shoots')
  const recall = { ...archive, operation: 'RECALL', categories: [], minBytes: null, minAgeDays: null } as PolicyDefinition
  expect(describeRule(recall)).toBe('Every archived file · in shoots')
  expect(describeRule({ ...recall, maxAgeDays: 1 })).toBe('Archived in the last 1 day · in shoots')
})

it('warns about limits, blocked files, purging and files found by the scan', () => {
  const notes = previewNotes(archive, preview).join('\n')
  for (const text of ['at most 2 files', '1 file (100 B) left out', 'can match more files', 'replaces the originals']) expect(notes).toContain(text)
  const plain = previewNotes({ ...archive, archiveMode: 'COPY', scanFirst: false }, { ...preview, mostPerRun: preview.matching, blocked: { fileCount: 0, sizeBytes: 0 }, lastScannedAt: null })
  expect(plain).toEqual(['Based on the catalog. This storage has no completed scan yet.'])
})
