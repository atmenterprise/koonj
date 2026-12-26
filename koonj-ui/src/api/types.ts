/** Legacy provider types. New connections are described by a connector id and preset instead. */
export const providerTypes = ['LOCAL', 'SMB', 'NAS', 'AWS_S3', 'MINIO', 'RUSTFS', 'SCALITY', 'CUSTOM_S3'] as const
export type ProviderType = typeof providerTypes[number]
export const storageRoles = ['SOURCE', 'TARGET', 'BOTH'] as const
export type StorageRole = typeof storageRoles[number]
export type StorageAuthMode = 'HOST_IDENTITY' | 'AWS_DEFAULT_CHAIN' | 'AWS_ASSUME_ROLE' | 'SECRET_REF'
  | 'ENCRYPTED_CREDENTIALS' | 'CONNECTOR_IDENTITY' | 'MIGRATION_REQUIRED'
export type StorageKind = 'MOUNTED' | 'OBJECT'
export type OptionValue = string | number | boolean

/** What the deployment allows for storage authentication. */
export interface AuthOptions {
  awsDefaultChainAllowed: boolean
  encryptedCredentialsAvailable: boolean
  /** Connector identity modes the server allows, such as gcp-adc. */
  identityModes?: Record<string, boolean>
}

/** One field of a connector's option or credential schema, as JSON Schema. */
export interface SchemaProperty {
  type: 'string' | 'integer' | 'boolean'
  title: string
  description?: string
  default?: OptionValue
  enum?: string[]
  pattern?: string
  format?: string
  minimum?: number
  maximum?: number
  maxLength?: number
  writeOnly?: boolean
}
export interface ConfigSchemaDTO { properties: Record<string, SchemaProperty>; required?: string[] }
export interface ConnectorPresetDTO { id: string; displayName: string; icon: string; defaults: Record<string, OptionValue> }
export interface ConnectorCapabilitiesDTO {
  kind: StorageKind
  archiveSource: boolean
  archiveTarget: boolean
  stub: 'SYMLINK' | 'STUB_FILE' | 'NONE'
  coldTiers: boolean
  capacity: boolean
  resumableWrites: boolean
}
export interface ConnectorDescriptorDTO {
  id: string
  version: string
  apiVersion: string
  displayName: string
  icon: string
  presets: ConnectorPresetDTO[]
  capabilities: ConnectorCapabilitiesDTO
  options: ConfigSchemaDTO
  credentialKinds: { id: string; displayName: string; fields: ConfigSchemaDTO }[]
  identityModes: string[]
}

/** A connector as a project sees it. */
export interface ProjectConnectorDTO {
  id: string
  version: string
  displayName: string
  builtIn: boolean
  enabled: boolean
  pinnedVersion: string | null
  versions: string[]
  descriptor: ConnectorDescriptorDTO
}

export type ConnectorSource = 'BUILT_IN' | 'BOOTSTRAP' | 'CATALOG' | 'UPLOAD'
export interface InstalledConnectorDTO {
  id: string
  version: string
  apiVersion: string
  displayName: string
  source: ConnectorSource
  sha256: string | null
  sizeBytes: number
  signerKeyId: string | null
  installedBy: string | null
  installedAt: string | null
  builtIn: boolean
  inUse: boolean
  descriptor: ConnectorDescriptorDTO
}
export interface AvailableConnectorDTO {
  id: string
  version: string
  apiVersion: string
  displayName: string
  sha256: string
  sizeBytes: number
  signerKeyId: string | null
  compatible: boolean
  /** True when this instance already has this exact version. */
  installed: boolean
  /** Absolute HTTPS location of the bundle, such as a GitHub release asset; browsers download it directly. */
  downloadUrl: string | null
  descriptor: ConnectorDescriptorDTO | null
}

/** The signed connector catalog, as every project user may browse it. */
export interface ConnectorCatalogDTO {
  configured: boolean
  error: string | null
  generatedAt: string | null
  entries: AvailableConnectorDTO[]
}
export interface ConnectorOverviewDTO {
  installed: InstalledConnectorDTO[]
  catalog: AvailableConnectorDTO[]
  catalogError: string | null
  catalogConfigured: boolean
  uploadAllowed: boolean
  unsignedAllowed: boolean
}

/** Credentials of one of the connector's kinds. The access key fields remain for older callers. */
export interface StorageCredentialInput {
  kind?: string
  fields?: Record<string, string>
  accessKeyId?: string
  secretAccessKey?: string
}

export interface CreateConnectionRequest {
  name: string
  connectorId: string
  preset: string
  role: StorageRole
  basePathOrBucket: string
  endpointUrl?: string | null
  options?: Record<string, OptionValue>
  authMode?: Exclude<StorageAuthMode, 'MIGRATION_REQUIRED'>
  identityMode?: string
  secretRef?: string
  credentials?: StorageCredentialInput
  awsRoleArn?: string
  active?: boolean
}

/** Where a connection lives: its connector and preset, and how the connector presents it. */
export interface ConnectorRef {
  connectorId: string | null
  preset: string | null
  /** The preset's name, such as "MinIO". Falls back to the connector id when the connector is not installed. */
  presetName: string | null
  /** Null when the connector is not installed. */
  storageKind: StorageKind | null
  providerType: ProviderType | null
}

export interface ConnectionIdentity extends ConnectorRef {
  id: string
  name: string
  role: StorageRole
  active: boolean
}

export interface CatalogLocationDTO extends ConnectionIdentity {
  bucket: string | null
}

export type StorageLocationStatusDTO = Pick<StorageConnectionDTO, keyof ConnectionIdentity
  | 'basePathOrBucket' | 'endpointUrl' | 'region'>

export interface StorageConnectionDTO extends ConnectionIdentity {
  basePathOrBucket: string
  endpointUrl: string | null
  options: Record<string, OptionValue>
  authMode: StorageAuthMode
  identityMode: string | null
  credentialKind: string | null
  secretRef: string | null
  awsRoleArn: string | null
  awsExternalId: string | null
  /** Legacy S3 fields, derived from options. */
  region: string | null
  objectPrefix: string | null
  pathStyleAccessEnabled: boolean
  createdAt: string
  updatedAt: string
}

export interface ConnectionHealthDTO {
  connectionId: string | null
  healthy: boolean
  message: string
  capacity?: { totalBytes: number; usedBytes: number; availableBytes: number } | null
}

export type ConnectionHealthState = 'ONLINE' | 'OFFLINE' | 'EMPTY' | 'UNCHECKED'

/** Last recorded health of an active connection. */
export interface ConnectionHealthStatusDTO {
  connectionId: string
  name: string
  state: ConnectionHealthState
  /** Null without the permission to view storage status. */
  message: string | null
  checkedAt: string | null
  offlineSince: string | null
  emptySince: string | null
  lastScanAt: string | null
  scanning: boolean
}

export interface ScanSourcesDTO {
  jobs: TransferJobDTO[]
  existingScanCount: number
  unavailableCount: number
}

export interface StorageUsageDTO {
  footprints: { connectionId: string; storageClass: string | null; fileCount: number; sizeBytes: number }[]
  reclaimed: { sourceConnectionId: string; targetConnectionId: string; fileCount: number; sizeBytes: number }[]
}

export const storageStates = ['LOCAL_ONLY', 'QUEUED_ARCHIVE', 'ARCHIVING', 'ARCHIVED', 'ARCHIVED_COPY', 'ARCHIVED_SYMLINK',
  'QUEUED_RECALL', 'RECALLING', 'FAILED'] as const
export type StorageState = typeof storageStates[number]

export type EntryType = 'FILE' | 'DIRECTORY' | 'SYMLINK'

export interface FileMetadataDTO {
  id: string
  connectionId: string
  entryType: EntryType
  symlinkTarget: string | null
  targetConnectionId: string | null
  relativePath: string
  fileName: string
  sizeBytes: number
  checksumSha256: string | null
  storageState: StorageState
  s3Key: string | null
  s3StorageClass: string | null
  lastModifiedAt: string | null
  /** Null when the storage does not report it. Excludes reads by Koonj. */
  lastAccessedAt: string | null
  archivedAt: string | null
  errorMessage: string | null
  /** Set on compressed files, links to them, and originals archived inside one, whose s3Key is the compressed file. */
  compression?: Compression | null
  originalSizeBytes?: number | null
  entryCount?: number | null
}

export interface FileAttributesDTO {
  owner: string | null
  createdAt: string | null
  lastAccessedAt: string | null
  author: string | null
  createdBy: string | null
  lastModifiedBy: string | null
  lastAccessedBy: string | null
}

export interface FileMovementDTO {
  id: number
  jobId: string
  recordedAt: string
  operation: 'ARCHIVE_COPY' | 'ARCHIVE_PURGE' | 'RECALL'
  outcome: 'VERIFIED' | 'FAILED'
  sourceLocation: string
  sourcePath: string
  targetLocation: string
  targetPath: string
  symlinkReference: string | null
  sourceChecksum: string | null
  targetChecksum: string | null
  sizeBytes: number
  archiveRemoved: boolean
  error: string | null
  compression?: Compression | null
}

export interface PageResponse<T> {
  content: T[]
  page: number
  size: number
  totalElements: number
  totalPages: number
}
export type PaginatedFileResponse = PageResponse<FileMetadataDTO>
export interface PageParams { page?: number; size?: number }
export interface CatalogParams extends PageParams {
  connectionId?: string
  storageState?: StorageState
  pathPrefix?: string
}

export const fileCategories = ['VIDEO', 'IMAGE', 'AUDIO', 'ARCHIVE', 'DATA', 'DOCUMENT', 'CODE', 'OTHER'] as const
export type FileCategory = typeof fileCategories[number]
export const sizeBands = ['UNDER_1_MB', 'UNDER_100_MB', 'UNDER_1_GB', 'UNDER_10_GB', 'OVER_10_GB'] as const
export type SizeBand = typeof sizeBands[number]
export type InsightsRows = 'TYPE' | 'SIZE' | 'LOCATION'
/** What a file's age is measured from: its last read or change, or only its last change. */
export type FileActivity = 'ACTIVITY' | 'MODIFIED'
export interface InsightsParams { connectionId?: string; folder?: string; staleDays: number; basis: FileActivity }
export interface InsightFilesParams extends PageParams {
  connectionId?: string
  /** Only files below this folder. */
  folder?: string
  category?: FileCategory
  sizeBand?: SizeBand
  minAgeDays?: number
  maxAgeDays?: number
  basis: FileActivity
}
export type InsightFilter = Omit<InsightFilesParams, 'page' | 'size' | 'minAgeDays'> & { minAgeDays: number }
export type ArchivePreviewParams = InsightFilter & { targetConnectionId?: string }
export type ArchiveUnusedRequest = Omit<InsightFilter, 'connectionId'> & {
  sourceConnectionId: string; targetConnectionId: string; storageClass?: string; archiveMode?: ArchiveMode
}
export interface InsightTotals { fileCount: number; sizeBytes: number }
export interface InsightsSummaryDTO {
  staleDays: number
  source: InsightTotals
  stale: InsightTotals
  archivedCopies: InsightTotals
  undated: InsightTotals
  /** Files aged by their last access as well. Zero when no source reports access times. */
  accessTimedFiles: number
  unclassifiedFiles: number
  quickWins: { category: FileCategory; extensions: string[]; extensionCount: number; totals: InsightTotals }[]
}
export interface AccessTimesDTO {
  connectionId: string
  name: string
  status: 'RECORDED' | 'NOT_REPORTED' | 'NOT_UPDATED' | 'BULK_READ'
  /** A UTC date, for BULK_READ. */
  bulkReadOn: string | null
}
/** What archiving the matching files of one source would do. */
export interface ArchivePreviewDTO {
  connectionId: string
  name: string
  matching: InsightTotals
  /** The files the next job would take, largest first. */
  batch: InsightTotals
  /** Files left out because the destination holds their path for another source. */
  blocked: InsightTotals
}
export interface InsightFolderDTO {
  connectionId: string
  /** Empty for a whole source, or null for the files directly in the listed folder. */
  path: string | null
  name: string | null
  source: InsightTotals
  stale: InsightTotals
}
export interface InsightFoldersDTO { folders: InsightFolderDTO[]; truncated: boolean }
/** Totals recorded on one UTC day. */
export interface TrendPointDTO { day: string; source: InsightTotals; stale: InsightTotals }
export interface AgeBucketDTO { minDays: number; maxDays: number | null; temperature: 'HOT' | 'WARM' | 'COLD' }
export interface InsightsHeatmapDTO {
  staleDays: number
  buckets: AgeBucketDTO[]
  rows: { key: string; label: string; cells: InsightTotals[] }[]
}

export type ArchiveMode = 'COPY' | 'PURGE'
export type Compression = 'ZIP' | 'TAR_GZ'
/** One file inside a compressed archive, by the path it had when it was archived. */
export interface BundleEntryDTO { path: string; sizeBytes: number; checksumSha256: string }
export type TransferOperation = 'ARCHIVE' | 'RECALL' | 'SCAN'
export type JobStatus = 'PENDING' | 'RUNNING' | 'PAUSING' | 'PAUSED' | 'STOPPING' | 'STOPPED' | 'COMPLETED' | 'PARTIAL_FAILURE' | 'FAILED'
export type JobAction = 'PAUSE' | 'RESUME' | 'STOP' | 'RESTART'
export type DayOfWeek = 'MONDAY' | 'TUESDAY' | 'WEDNESDAY' | 'THURSDAY' | 'FRIDAY' | 'SATURDAY' | 'SUNDAY'
/** Weekly hours that slow down or hold bulk transfers. An end at or before the start is on the next day. */
export interface TransferWindowDTO {
  days: DayOfWeek[]; start: string; end: string; mode: 'LIMIT' | 'BLOCK'; maxFiles: number | null; maxBytesPerSecond: number | null
}
export interface TransferLimitsRequest { zone: string; windows: TransferWindowDTO[] }
export interface TransferLimitsDTO extends TransferLimitsRequest {
  connectionId: string
  /** What applies now, and when that changes. */
  current: { blocked: boolean; maxFiles: number | null; maxBytesPerSecond: number | null; until: string | null }
}
export interface ArchiveActivityDTO { currentFile: string | null; requestedPaths: string[]; currentFiles?: string[] }

export interface TransferJobDTO {
  /** While a pending job waits for a connection that blocks transfers. */
  heldUntil?: string | null
  id: string
  operation: TransferOperation
  status: JobStatus
  sourceConnectionId: string
  targetConnectionId: string | null
  requestedPaths: string[]
  archiveMode?: ArchiveMode
  deleteFromTarget?: boolean
  compression?: Compression | null
  extract?: boolean
  totalFiles: number
  processedFiles: number
  failedFiles: number
  totalBytes: number
  transferredBytes: number
  createdAt: string
  startedAt?: string | null
  completedAt: string | null
  details: string | null
  triggeredBy: string | null
  triggeredByName?: string | null
  controllable?: boolean
  restartedFrom?: string | null
  restartedAs?: string | null
  /** The automation policy run that created the job. */
  policyRunId?: string | null
}

export type PolicyEvent = 'STARTED' | 'SUCCEEDED' | 'FAILED' | 'NO_MATCHES'
/** What a policy does to which files. A recall reads from the archive in `sourceConnectionId`. */
export interface PolicyDefinition {
  operation: Exclude<TransferOperation, 'SCAN'>
  sourceConnectionId: string
  targetConnectionId: string
  folder: string | null
  categories: FileCategory[]
  minBytes: number | null
  maxBytes: number | null
  /** Days since a file was used, or for a recall since it was archived. */
  minAgeDays: number | null
  maxAgeDays: number | null
  basis: FileActivity
  archiveMode: ArchiveMode
  storageClass: string | null
  scanFirst: boolean
  /** Limits of one run, or null for none. */
  maxFiles: number | null
  maxTransferBytes: number | null
  channelIds: string[]
  notifyOn: PolicyEvent[]
}
export interface PolicyScheduleSettings {
  /** A Spring cron expression, second first. */
  cron: string
  zone: string
}
export interface PolicyRequest extends PolicyScheduleSettings {
  name: string
  enabled: boolean
  definition: PolicyDefinition
}
export type PolicyRunState = 'SCANNING' | 'WAITING' | 'RUNNING' | 'COMPLETED' | 'PARTIAL_FAILURE' | 'FAILED' | 'STOPPED' | 'NO_MATCHES' | 'SKIPPED'
export interface PolicyRunDTO {
  id: string
  policyId: string
  policyName: string
  definition: PolicyDefinition
  trigger: 'SCHEDULE' | 'MANUAL'
  state: PolicyRunState
  scheduledFor: string | null
  triggeredBy: string | null
  currentJobId: string | null
  /** Null until the files have been counted. */
  matchedFiles: number | null
  matchedBytes: number | null
  batches: number
  succeededFiles: number
  failedFiles: number
  skippedFiles: number
  transferredBytes: number
  reason: string | null
  createdAt: string
  completedAt: string | null
}
export interface PolicyDTO extends PolicyRequest {
  id: string
  nextRunAt: string | null
  owner: string | null
  createdAt: string
  updatedAt: string
  lastRun: PolicyRunDTO | null
}
export interface PolicyRunDetailsDTO { run: PolicyRunDTO; jobs: TransferJobDTO[] }
export interface PolicyPreviewDTO {
  matching: InsightTotals
  /** The most that one run can transfer within its limits. */
  mostPerRun: InsightTotals
  firstBatch: InsightTotals
  /** Files left out because the destination holds their path for another source. */
  blocked: InsightTotals
  samples: { path: string; sizeBytes: number }[]
  nextRuns: string[]
  lastScannedAt: string | null
  accessTimes: AccessTimesDTO | null
}
export interface PolicyChannelDTO { id: string; name: string; type: 'WEBHOOK' | 'SLACK' | 'TEAMS' | 'EMAIL'; enabled: boolean }

export interface JobEventDTO {
  id: number
  recordedAt: string
  level: 'INFO' | 'WARNING' | 'ERROR'
  path: string | null
  message: string
}

type TransferSelection = { paths: string[]; fileIds?: string[] } | { fileIds: string[]; paths?: string[] }
type TransferEndpoints = { sourceConnectionId: string; targetConnectionId: string }
export type ArchiveRequest = TransferEndpoints & TransferSelection & { storageClass?: string; archiveMode?: ArchiveMode; compression?: Compression }
type MountedFolderSelection = { targetFolderPaths: string[]; paths?: string[]; fileIds?: string[] }
export type RecallRequest = TransferEndpoints & (TransferSelection | MountedFolderSelection) & { deleteFromTarget?: boolean; extract?: boolean }

export interface DashboardSummaryDTO {
  reclaimedLocalBytes: number
  s3ArchivedBytes: number
  totalCatalogedFiles: number
  activeTransferCount: number
}


export interface ServerTelemetryDTO {
  health: string
  instance: string
  sampledAt: string
  uptimeSeconds: number
  javaVersion: string
  heapUsedBytes: number
  heapCommittedBytes: number
  livePlatformThreads: number
  availableProcessors: number
  components: Record<string, string>
}

export interface CatalogMetadataValues {
  tags: string[]
  properties: { name: string; value: string }[]
  description?: string | null
}

export interface CatalogMetadataTarget {
  scope: 'FILE' | 'FOLDER'
  path: string
}

export interface CatalogFavoriteTarget extends CatalogMetadataTarget {
  connectionId: string
}

export interface CatalogFavorite extends CatalogFavoriteTarget {
  connectionName: string
}

export interface CatalogMetadataEntry extends CatalogMetadataTarget {
  values: CatalogMetadataValues
}

export interface CatalogMetadataWriteRequest {
  targets: CatalogMetadataTarget[]
  values: CatalogMetadataValues
  mode: 'REPLACE' | 'MERGE'
}
