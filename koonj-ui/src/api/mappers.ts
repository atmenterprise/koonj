import { bytes } from '../shared/format'
import type { Compression, ConnectorRef, DashboardSummaryDTO, FileMetadataDTO, JobStatus, PaginatedFileResponse,
  StorageState, TransferJobDTO, PolicyRunDTO, PolicyRunState } from './types'

const mountedConnectors = new Set(['local', 'smb'])

/** Whether a connection is object storage. The server reports this from the connector's descriptor. */
export function isObjectStorage(location: Pick<ConnectorRef, 'storageKind' | 'connectorId'>) {
  if (location.storageKind) return location.storageKind === 'OBJECT'
  // The connector is not installed here: assume object storage unless it is one of the mounted built-ins.
  return !!location.connectorId && !mountedConnectors.has(location.connectorId)
}

/** A short label for where a connection lives, such as "MinIO" or "NFS". */
export function connectorLabel(location: Pick<ConnectorRef, 'presetName' | 'connectorId'>) {
  return location.presetName ?? location.connectorId ?? 'Unknown storage'
}

/** What a pending job waits for, in the viewer's time zone. */
export function queuedLabel(job: Pick<TransferJobDTO, 'heldUntil'>, now = new Date()) {
  if (!job.heldUntil) return 'Queued'
  const until = new Date(job.heldUntil)
  // The window has ended, but another transfer can still use the same files.
  if (until <= now) return 'Waiting for storage'
  return 'Waiting until ' + new Intl.DateTimeFormat('en-GB', { hour: '2-digit', minute: '2-digit',
    ...(until.toDateString() === now.toDateString() ? {} : { weekday: 'short' }) }).format(until)
}

export function isActiveJob(job: TransferJobDTO) {
  return ['PENDING', 'RUNNING', 'PAUSING', 'STOPPING'].includes(job.status)
}

export const stateLabels: Record<StorageState, string> = {
  LOCAL_ONLY: 'Local', QUEUED_ARCHIVE: 'Queued for archive', ARCHIVING: 'Archiving',
  ARCHIVED: 'Archived', ARCHIVED_COPY: 'Archived · Copy', ARCHIVED_SYMLINK: 'Archived', QUEUED_RECALL: 'Queued for recall',
  RECALLING: 'Recalling', FAILED: 'Failed',
}

export const compressionLabels: Record<Compression, string> = { ZIP: 'ZIP', TAR_GZ: 'TAR.GZ' }
export const compressionExtensions: Record<Compression, string> = { ZIP: '.zip', TAR_GZ: '.tar.gz' }

type PackedFields = Pick<FileMetadataDTO, 'compression' | 's3Key' | 'relativePath'>
/** A file Koonj compressed, or the link to one, rather than an original that was archived inside it. */
export function isPacked(file: PackedFields): file is PackedFields & { compression: Compression } {
  return !!file.compression && file.s3Key === file.relativePath
}

export function fileStateLabel(file: Pick<FileMetadataDTO, 'storageState'> & Partial<PackedFields>) {
  const label = stateLabels[file.storageState]
  return file.compression && label.startsWith('Archived') ? 'Zipped · ' + label : label
}

export const jobLabels: Record<JobStatus, string> = {
  PENDING: 'Pending', RUNNING: 'Running', PAUSING: 'Pausing', PAUSED: 'Paused', STOPPING: 'Stopping',
  STOPPED: 'Stopped', COMPLETED: 'Completed', PARTIAL_FAILURE: 'Partial failure', FAILED: 'Failed',
}

export const policyRunLabels: Record<PolicyRunState, string> = {
  SCANNING: 'Scanning', WAITING: 'Waiting', RUNNING: 'Running', COMPLETED: 'Completed', PARTIAL_FAILURE: 'Partial failure',
  FAILED: 'Failed', STOPPED: 'Stopped', NO_MATCHES: 'Nothing matched', SKIPPED: 'Skipped',
}
export const isActiveRun = (run?: Pick<PolicyRunDTO, 'state'> | null) => !!run && ['SCANNING', 'WAITING', 'RUNNING'].includes(run.state)

export const operationLabels = { ARCHIVE: 'Archive', RECALL: 'Recall', SCAN: 'Scan' } as const

export function catalogTablePage(page: PaginatedFileResponse) {
  return { ...page, content: page.content.map(file => ({
    file, sizeLabel: bytes(file.sizeBytes), stateLabel: stateLabels[file.storageState],
  })) }
}

export interface FolderNode { name: string; prefix: string; children: FolderNode[] }

export function folderTree(paths: string[]): FolderNode[] {
  const roots: FolderNode[] = []
  const byPrefix = new Map<string, FolderNode>()
  for (const path of paths) {
    const parts = path.split('/').slice(0, -1)
    let prefix = ''
    let siblings = roots
    for (const name of parts) {
      prefix += name + '/'
      let node = byPrefix.get(prefix)
      if (!node) {
        node = { name, prefix, children: [] }
        siblings.push(node)
        byPrefix.set(prefix, node)
      }
      siblings = node.children
    }
  }
  return roots
}

export function dashboardSummary(files: FileMetadataDTO[], jobs: TransferJobDTO[]): DashboardSummaryDTO {
  const objects = files.filter(file => file.entryType === 'FILE' && file.storageState === 'ARCHIVED' && !file.targetConnectionId)
  const archiveSizes = new Map(objects.map(file => [JSON.stringify([file.connectionId, file.relativePath]), file.sizeBytes]))
  const reclaimedLocalBytes = files.reduce((sum, file) => file.entryType === 'SYMLINK' && file.targetConnectionId && file.s3Key
    ? sum + (archiveSizes.get(JSON.stringify([file.targetConnectionId, file.s3Key])) ?? 0) : sum, 0)
  return { reclaimedLocalBytes, s3ArchivedBytes: objects.reduce((sum, file) => sum + file.sizeBytes, 0),
    totalCatalogedFiles: files.filter(file => file.entryType !== 'DIRECTORY').length,
    activeTransferCount: jobs.filter(job => job.operation !== 'SCAN' && isActiveJob(job)).length }
}
