import { describe, expect, it } from 'vitest'
import type { FileMetadataDTO, StorageState } from '../../api/types'
import { fileIcon, filterEntries } from './catalogView'

const file = (fileName: string, storageState: StorageState = 'LOCAL_ONLY', entryType: FileMetadataDTO['entryType'] = 'FILE') =>
  ({ kind: 'file' as const, file: { fileName, storageState, entryType } as FileMetadataDTO })
const folder = (name: string) => ({ kind: 'folder' as const, node: { name } })

describe('catalog folder filters', () => {
  const entries = [folder('Renders'), file('render-final.mov', 'ARCHIVED'), file('notes.md'), file('plate.exr', 'FAILED'), file('copy.mov', 'ARCHIVED_COPY')]

  it('returns the same entries when no filter applies', () => {
    expect(filterEntries(entries, '  ', 'all')).toBe(entries)
  })

  it('matches folder and file names without regard to case', () => {
    expect(filterEntries(entries, 'REND', 'all')).toEqual([entries[0], entries[1]])
  })

  it('groups archived states and hides folders while a state filter applies', () => {
    expect(filterEntries(entries, '', 'archived')).toEqual([entries[1], entries[4]])
    expect(filterEntries(entries, 'copy', 'archived')).toEqual([entries[4]])
    expect(filterEntries(entries, '', 'failed')).toEqual([entries[3]])
  })
})

it('chooses file-type icons from extensions and marks symlinks', () => {
  expect(fileIcon({ fileName: 'shot_010.EXR', entryType: 'FILE' })).toBe('fileImage')
  expect(fileIcon({ fileName: 'interview.mp4', entryType: 'FILE' })).toBe('fileVideo')
  expect(fileIcon({ fileName: 'budget.xlsx', entryType: 'FILE' })).toBe('fileSpreadsheet')
  expect(fileIcon({ fileName: 'archive.tar.gz', entryType: 'FILE' })).toBe('fileArchive')
  expect(fileIcon({ fileName: 'README', entryType: 'FILE' })).toBe('file')
  expect(fileIcon({ fileName: 'linked.mov', entryType: 'SYMLINK' })).toBe('link')
})
