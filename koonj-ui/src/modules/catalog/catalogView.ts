import type { FileMetadataDTO, StorageState } from '../../api/types'
import type { IconName } from '../../shared/ui/primitives'

/** Storage-state groups offered by the catalog's "Show" filter. */
export const stateFilters = {
  all: { label: 'All items', states: undefined },
  local: { label: 'On source', states: ['LOCAL_ONLY'] },
  archived: { label: 'Archived', states: ['ARCHIVED', 'ARCHIVED_COPY', 'ARCHIVED_SYMLINK'] },
  moving: { label: 'In progress', states: ['QUEUED_ARCHIVE', 'ARCHIVING', 'QUEUED_RECALL', 'RECALLING'] },
  failed: { label: 'Failed', states: ['FAILED'] },
} as const satisfies Record<string, { label: string; states?: readonly StorageState[] }>
export type StateFilter = keyof typeof stateFilters

type Entry = { kind: 'folder'; node: { name: string } } | { kind: 'file'; file: FileMetadataDTO }

/** Filters one folder's entries by name and storage state. Folders are kept only when no state filter applies. */
export function filterEntries<T extends Entry>(entries: T[], query: string, state: StateFilter): T[] {
  const term = query.trim().toLowerCase()
  const states: readonly StorageState[] | undefined = stateFilters[state].states
  if (!term && !states) return entries
  return entries.filter(entry => {
    if (entry.kind === 'folder') return !states && entry.node.name.toLowerCase().includes(term)
    return (!states || states.includes(entry.file.storageState)) && (!term || entry.file.fileName.toLowerCase().includes(term))
  })
}

const kinds: [RegExp, IconName][] = [
  [/\.(png|jpe?g|gif|webp|svg|tiff?|bmp|heic|raw|cr2|nef|dng|psd|exr)$/i, 'fileImage'],
  [/\.(mov|mp4|m4v|mkv|avi|mxf|webm|r3d|braw|prores)$/i, 'fileVideo'],
  [/\.(wav|mp3|flac|aac|aiff?|ogg|m4a)$/i, 'fileAudio'],
  [/\.(zip|tar|gz|tgz|bz2|xz|7z|rar|zst)$/i, 'fileArchive'],
  [/\.(xlsx?|csv|tsv|ods|parquet)$/i, 'fileSpreadsheet'],
  [/\.(js|ts|tsx|jsx|py|java|go|rs|c|cpp|h|sh|json|ya?ml|xml|sql|html|css)$/i, 'fileCode'],
  [/\.(txt|md|pdf|docx?|rtf|odt|pages|log)$/i, 'fileText'],
]

/** A file-type icon chosen from the file name's extension. */
export function fileIcon(file: Pick<FileMetadataDTO, 'fileName' | 'entryType'>): IconName {
  if (file.entryType === 'SYMLINK') return 'link'
  return kinds.find(([pattern]) => pattern.test(file.fileName))?.[1] ?? 'file'
}
