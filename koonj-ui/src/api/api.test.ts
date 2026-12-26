import { MutationObserver, QueryClient, QueryObserver } from '@tanstack/react-query'
import AxiosMockAdapter from 'axios-mock-adapter'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { apiClient, ApiError } from './client'
import { accessToken } from '../auth/keycloak'

vi.mock('../auth/keycloak', () => ({ accessToken: vi.fn() }))
import { archiveMutationOptions, recallMutationOptions } from './hooks/mutations'
import { jobHistoryKey, jobPollingInterval, queryKeys, transferJobsOptions } from './hooks/queries'
import { catalogTablePage, connectorLabel, isObjectStorage } from './mappers'
import { connectorService } from './services/connectorService'
import { catalogService } from './services/catalogService'
import { insightsService } from './services/insightsService'
import { connectionService } from './services/connectionService'
import { policyService } from './services/policyService'
import { transferService } from './services/transferService'
import type { ArchiveRequest, FileMetadataDTO, PageResponse, PolicyRequest, RecallRequest, TransferJobDTO } from './types'

const file: FileMetadataDTO = {
  id: 'file-id', connectionId: 'local-id', entryType: 'FILE', symlinkTarget: null, targetConnectionId: null, relativePath: 'docs/report.txt',
  fileName: 'report.txt', sizeBytes: 1200, checksumSha256: null, storageState: 'LOCAL_ONLY', s3Key: null,
  s3StorageClass: 'STANDARD', lastModifiedAt: '2026-11-20T16:00:00Z', lastAccessedAt: null, archivedAt: null, errorMessage: null,
}
const job: TransferJobDTO = {
  id: 'job-id', operation: 'ARCHIVE', status: 'PENDING', sourceConnectionId: 'local-id', targetConnectionId: 's3-id',
  requestedPaths: ['docs/report.txt'], totalFiles: 0, processedFiles: 0, failedFiles: 0, totalBytes: 0,
  transferredBytes: 0, createdAt: '2026-11-20T16:00:00Z', completedAt: null, details: null, triggeredBy: 'operator@appsthatmatter.uk',
}

let mock: AxiosMockAdapter
let client: QueryClient
beforeEach(() => {
  vi.mocked(accessToken).mockReset().mockResolvedValue('test-token')
  mock = new AxiosMockAdapter(apiClient, { onNoMatch: 'throwException' })
  client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
})
afterEach(() => { mock.restore(); client.clear() })

it('reads storage status without invoking the manual write probe', async () => {
  const result = { connectionId: 'local-id', healthy: false, message: 'File or path not found' }
  mock.onGet('/connections/local-id/status').reply(200, result)
  expect(await connectionService.getStatus('local-id')).toEqual(result)
  expect(mock.history.post).toHaveLength(0)
})

it('reads and saves transfer windows', async () => {
  const window = { days: ['MONDAY' as const], start: '09:00', end: '18:00', mode: 'LIMIT' as const, maxFiles: 4, maxBytesPerSecond: null }
  const saved = { connectionId: 'local-id', zone: 'UTC', windows: [window], current: { blocked: false, maxFiles: 4, maxBytesPerSecond: null, until: null } }
  mock.onGet('/connections/transfer-limits').reply(200, [saved])
  mock.onPut('/connections/local-id/transfer-limits', { zone: 'UTC', windows: [window] }).reply(200, saved)
  expect(await connectionService.getTransferLimits()).toEqual([saved])
  expect(await connectionService.saveTransferLimits('local-id', { zone: 'UTC', windows: [window] })).toEqual(saved)
})

it('starts a connection check and reads recorded health', async () => {
  const status = { connectionId: 'local-id', name: 'NAS', state: 'OFFLINE', message: null, checkedAt: '2026-12-25T10:00:00Z',
    offlineSince: '2026-12-25T10:00:00Z', emptySince: null, lastScanAt: null, scanning: false }
  mock.onPost('/connections/health/check').reply(202, { checkedAfter: '2026-12-25T09:59:30Z' })
  mock.onGet('/connections/health').reply(200, [status])
  expect(await connectionService.checkHealth('local-id')).toEqual({ checkedAfter: '2026-12-25T09:59:30Z' })
  expect(mock.history.post[0].params).toEqual({ connectionId: 'local-id' })
  expect(await connectionService.getHealth()).toEqual([status])
})

it('clears the catalog of empty storage only when asked to', async () => {
  mock.onPost('/catalog/scan/local-id').reply(202, job)
  await catalogService.triggerScan('local-id')
  await catalogService.triggerScan('local-id', true)
  expect(mock.history.post.map(request => request.params)).toEqual([undefined, { acceptEmpty: true }])
})

it('reads insights with the filters the server expects', async () => {
  const totals = { fileCount: 2, sizeBytes: 7000 }
  const heatmap = { staleDays: 90, buckets: [{ minDays: 0, maxDays: null, temperature: 'HOT' }], rows: [{ key: 'VIDEO', label: 'Video', cells: [totals] }] }
  mock.onGet('/insights/heatmap', { params: { connectionId: 'local-id', staleDays: 90, basis: 'ACTIVITY', rows: 'TYPE' } }).reply(200, heatmap)
  expect(await insightsService.getHeatmap({ connectionId: 'local-id', staleDays: 90, basis: 'ACTIVITY', rows: 'TYPE' })).toEqual(heatmap)
  const params = { category: 'VIDEO', sizeBand: 'OVER_10_GB', minAgeDays: 180, maxAgeDays: 365, basis: 'MODIFIED', page: 0, size: 25 } as const
  mock.onGet('/insights/files', { params }).reply(200, { content: [file], page: 0, size: 25, totalElements: 1, totalPages: 1 })
  expect((await insightsService.getFiles(params)).content).toEqual([file])
  const access = [{ connectionId: 'local-id', name: 'NAS', status: 'BULK_READ', bulkReadOn: '2026-11-20' }]
  mock.onGet('/insights/access-times', { params: { staleDays: 90 } }).reply(200, access)
  expect(await insightsService.getAccessTimes(90)).toEqual(access)
  const scope = { connectionId: 'local-id', staleDays: 180, basis: 'ACTIVITY' } as const
  const folders = { folders: [{ connectionId: 'local-id', path: 'shoots/2021', name: '2021', source: totals, stale: totals }], truncated: false }
  mock.onGet('/insights/folders', { params: { ...scope, folder: 'shoots' } }).reply(200, folders)
  expect(await insightsService.getFolders({ ...scope, folder: 'shoots' })).toEqual(folders)
  const trend = [{ day: '2026-12-01', source: totals, stale: totals }]
  mock.onGet('/insights/trend', { params: scope }).reply(200, trend)
  expect(await insightsService.getTrend(scope)).toEqual(trend)
  const filter = { connectionId: 'local-id', folder: 'shoots', minAgeDays: 180, basis: 'ACTIVITY' } as const
  mock.onGet('/insights/files/export', { params: filter }).reply(200, 'csv')
  expect(await insightsService.exportFiles(filter)).toBe('csv')
})

it('manages, previews and runs automation policies', async () => {
  const settings: PolicyRequest = { name: 'Nightly', enabled: true, cron: '0 0 2 * * *', zone: 'Europe/London', definition: {
    operation: 'ARCHIVE', sourceConnectionId: 'local-id', targetConnectionId: 's3-id', folder: null, categories: ['VIDEO'], minBytes: 1, maxBytes: null,
    minAgeDays: 90, maxAgeDays: null, basis: 'ACTIVITY', archiveMode: 'COPY', storageClass: 'STANDARD', scanFirst: true, maxFiles: null,
    maxTransferBytes: null, channelIds: ['channel-id'], notifyOn: ['FAILED'] } }
  const policy = { ...settings, id: 'policy-id' }
  const run = { id: 'run-id', policyId: 'policy-id', state: 'SCANNING' }
  mock.onGet('/policies').reply(200, [policy])
  mock.onPost('/policies', settings).reply(201, policy)
  mock.onPut('/policies/policy-id', settings).reply(200, policy)
  mock.onPost('/policies/policy-id/enabled', { enabled: false }).reply(200, { ...policy, enabled: false })
  mock.onDelete('/policies/policy-id').reply(204)
  mock.onPost('/policies/policy-id/run').reply(202, run)
  mock.onPost('/policies/preview', { definition: settings.definition, cron: settings.cron, zone: settings.zone }).reply(200, { nextRuns: [] })
  mock.onGet('/policies/channels').reply(200, [])
  mock.onGet('/policies/runs', { params: { policyId: 'policy-id', page: 0, size: 25 } }).reply(200, { content: [run], page: 0, size: 25, totalElements: 1, totalPages: 1 })
  mock.onGet('/policies/runs/run-id').reply(200, { run, jobs: [job] })
  mock.onPost('/policies/runs/run-id/stop').reply(200, { ...run, state: 'STOPPED' })
  expect(await policyService.getPolicies()).toEqual([policy])
  expect(await policyService.savePolicy(settings)).toEqual(policy)
  expect(await policyService.savePolicy(settings, 'policy-id')).toEqual(policy)
  expect((await policyService.setEnabled('policy-id', false)).enabled).toBe(false)
  await policyService.deletePolicy('policy-id')
  expect(await policyService.runPolicy('policy-id')).toEqual(run)
  expect(await policyService.preview({ definition: settings.definition, cron: settings.cron, zone: settings.zone })).toEqual({ nextRuns: [] })
  expect(await policyService.getChannels()).toEqual([])
  expect((await policyService.getRuns({ policyId: 'policy-id', page: 0, size: 25 })).content).toEqual([run])
  expect((await policyService.getRun('run-id')).jobs).toEqual([job])
  expect((await policyService.stopRun('run-id')).state).toBe('STOPPED')
})

it('archives an insight by filter without sending a file list', async () => {
  const filter = { category: 'VIDEO', minAgeDays: 180, basis: 'ACTIVITY' } as const
  const preview = [{ connectionId: 'local-id', name: 'NAS', matching: { fileCount: 2, sizeBytes: 7000 },
    batch: { fileCount: 2, sizeBytes: 7000 }, blocked: { fileCount: 0, sizeBytes: 0 } }]
  mock.onGet('/insights/archive-preview', { params: { ...filter, targetConnectionId: 's3-id' } }).reply(200, preview)
  expect(await insightsService.getArchivePreview({ ...filter, targetConnectionId: 's3-id' })).toEqual(preview)
  const payload = { ...filter, sourceConnectionId: 'local-id', targetConnectionId: 's3-id', archiveMode: 'PURGE' } as const
  mock.onPost('/insights/archive', payload).reply(202, job)
  expect(await insightsService.archiveUnused(payload)).toEqual(job)
})

describe('catalog API', () => {
  it('queues all source scans with a single request and reads the already-scanning count', async () => {
    const result = { jobs: [{ ...job, operation: 'SCAN' }], existingScanCount: 2, unavailableCount: 1 }
    mock.onPost('/catalog/scan/sources').reply(202, result)
    expect(await catalogService.scanSources()).toEqual(result)
    expect(mock.history.post).toHaveLength(1)
  })

  it('forwards server pagination, filters and cancellation, and maps Explorer rows', async () => {
    const abort = new AbortController()
    const params = { connectionId: file.connectionId, page: 1, size: 50, pathPrefix: 'docs/', storageState: 'LOCAL_ONLY' } as const
    const response: PageResponse<FileMetadataDTO> = { content: [file], page: 1, size: 50, totalElements: 51, totalPages: 2 }
    mock.onGet('/catalog/files', { params }).reply(config => {
      expect(config.signal).toBe(abort.signal)
      return [200, response]
    })
    const mapped = catalogTablePage(await catalogService.getFiles(params, abort.signal))
    expect(mapped).toEqual({ ...response, content: [{ file, sizeLabel: '1.2 KB', stateLabel: 'Local' }] })
  })

  it('preserves cancellation instead of returning an API error', async () => {
    const abort = new AbortController()
    abort.abort()
    await expect(catalogService.getFiles({}, abort.signal)).rejects.toMatchObject({ code: 'ERR_CANCELED' })
    expect(mock.history.get).toHaveLength(0)
  })
})

it('reads a page of the files inside a compressed archive', async () => {
  const page = { content: [{ path: 'docs/a.txt', sizeBytes: 3, checksumSha256: 'abc' }], page: 1, size: 50, totalElements: 51, totalPages: 2 }
  mock.onGet('/catalog/files/file-id/contents', { params: { page: 1, size: 50 } }).reply(200, page)
  expect(await catalogService.getFileContents('file-id', 1)).toEqual(page)
})

describe('transfers and cache invalidation', () => {
  const filesKey = [...queryKeys.files, { page: 0 }]
  beforeEach(() => client.setQueryData(filesKey, []))

  it('posts the exact archive payload and invalidates catalog and jobs', async () => {
    const payload: ArchiveRequest = { sourceConnectionId: 'local-id', targetConnectionId: 's3-id',
      paths: ['docs/report.txt'], storageClass: 'STANDARD', archiveMode: 'PURGE', compression: 'ZIP' }
    mock.onPost('/transfers/archive').reply(config => {
      expect(JSON.parse(config.data)).toEqual(payload)
      return [202, job]
    })
    expect(await new MutationObserver(client, archiveMutationOptions(client)).mutate(payload)).toEqual(job)
    expect(client.getQueryState(filesKey)?.isInvalidated).toBe(true)
    expect(client.getQueryState(jobHistoryKey)?.isInvalidated).toBe(true)
    expect(client.getQueryData(jobHistoryKey)).toEqual([job])
  })

  it('posts the exact recall payload and invalidates catalog and jobs', async () => {
    const payload: RecallRequest = { sourceConnectionId: 's3-id', targetConnectionId: 'local-id', fileIds: ['file-id'] }
    const recall = { ...job, ...payload, operation: 'RECALL' }
    mock.onPost('/transfers/recall').reply(config => {
      expect(JSON.parse(config.data)).toEqual(payload)
      return [202, recall]
    })
    expect(await new MutationObserver(client, recallMutationOptions(client)).mutate(payload)).toEqual(recall)
    expect(client.getQueryState(filesKey)?.isInvalidated).toBe(true)
    expect(client.getQueryState(jobHistoryKey)?.isInvalidated).toBe(true)
  })

  it('reads through every job page before deciding whether to poll', async () => {
    const done = { ...job, id: 'complete', status: 'COMPLETED' }
    mock.onGet('/transfers/jobs', { params: { page: 0, size: 200 } }).reply(200, { totalPages: 2, content: [done] })
    mock.onGet('/transfers/jobs', { params: { page: 1, size: 200 } }).replyOnce(200, { content: [job] })
      .onGet('/transfers/jobs', { params: { page: 1, size: 200 } }).reply(200, { content: [{ ...job, status: 'COMPLETED' }] })
    expect(jobPollingInterval(await client.fetchQuery(transferJobsOptions))).toBe(3000)
    expect(jobPollingInterval(await client.fetchQuery(transferJobsOptions))).toBe(false)
    expect(client.getQueryState(filesKey)?.isInvalidated).toBe(true)
  })
})

describe('API errors', () => {
  it.each([[400, 'Provide at least one path or file ID'], [404, 'Transfer job was not found'],
    [500, 'The request could not be completed']])('normalizes HTTP %i into query error state', async (status, message) => {
    mock.onGet('/transfers/jobs/missing').reply(status, { status, error: 'HTTP error', message })
    const observer = new QueryObserver(client, { queryKey: ['job', 'missing'],
      queryFn: ({ signal }) => transferService.getJobById('missing', signal) })
    const result = await observer.refetch()
    expect(result.isError).toBe(true)
    expect(result.error).toBeInstanceOf(ApiError)
    expect(result.error).toMatchObject({ status, message, timestamp: expect.any(String), validationErrors: {} })
  })
})

describe('API authentication', () => {
  it('attaches a token and retries a 401 once after forced refresh', async () => {
    vi.mocked(accessToken).mockImplementation(async validity => {
      if (validity === -1) vi.mocked(accessToken).mockResolvedValue('refreshed-token')
      return 'test-token'
    })
    mock.onGet('/transfers/jobs/job-id').replyOnce(config => {
      expect(config.headers?.Authorization).toBe('Bearer test-token')
      return [401, {}]
    }).onGet('/transfers/jobs/job-id').reply(config => {
      expect(config.headers?.Authorization).toBe('Bearer refreshed-token')
      return [200, job]
    })
    await expect(transferService.getJobById('job-id')).resolves.toEqual(job)
    expect(vi.mocked(accessToken).mock.calls.map(([validity]) => validity)).toEqual([30, -1, 30])
  })

  it('stops after one retry and normalizes a denied role', async () => {
    mock.onGet('/transfers/jobs/job-id').reply(401, {})
    mock.onPost('/transfers/archive').reply(403, {})
    await expect(transferService.getJobById('job-id')).rejects.toMatchObject({ status: 401 })
    expect(mock.history.get).toHaveLength(2)
    await expect(transferService.archiveFiles({
      sourceConnectionId: 'local-id', targetConnectionId: 's3-id', paths: ['docs/report.txt'],
    })).rejects.toMatchObject({ status: 403, message: 'Insufficient permissions for this action' })
  })
})

describe('connectors API', () => {
  const descriptor = {
    id: 'gcs', version: '1.0.0', apiVersion: '1.1', displayName: 'Google Cloud Storage', icon: 'cloud',
    presets: [{ id: 'default', displayName: 'Google Cloud Storage', icon: 'cloud', defaults: {} }],
    capabilities: { kind: 'OBJECT', archiveSource: false, archiveTarget: true, stub: 'NONE', coldTiers: true, capacity: false, resumableWrites: true },
    options: { properties: { projectId: { type: 'string', title: 'Project ID' } } },
    credentialKinds: [{ id: 'service-account', displayName: 'Service account key', fields: { properties: {}, required: ['json'] } }],
    identityModes: ['gcp-adc', 'anonymous'],
  } as const

  it('lists project connectors and enables one without a pinned version', async () => {
    mock.onGet('/connectors', { params: { enabledOnly: true } }).reply(200, [{ id: 'gcs', version: '1.0.0', displayName: 'GCS',
      builtIn: false, enabled: true, pinnedVersion: null, versions: ['1.0.0'], descriptor }])
    mock.onPut('/connectors/gcs/enabled').reply(200, {})
    expect((await connectorService.getProjectConnectors(true))[0].descriptor.capabilities.kind).toBe('OBJECT')
    await connectorService.setEnabled('gcs', true)
    expect(JSON.parse(mock.history.put[0].data)).toEqual({ enabled: true, pinnedVersion: null })
  })

  it('installs from the catalog, uploads bundles as multipart and removes one version', async () => {
    mock.onPost('/admin/connectors').reply(200, { id: 'gcs', version: '1.0.0' })
    mock.onDelete('/admin/connectors/gcs').reply(204)
    await connectorService.install('gcs', '1.0.0')
    expect(JSON.parse(mock.history.post[0].data)).toEqual({ id: 'gcs', version: '1.0.0' })
    await connectorService.upload(new File([new Uint8Array([80, 75])], 'gcs.connector.zip', { type: 'application/zip' }))
    expect(mock.history.post[1].data).toBeInstanceOf(FormData)
    expect((mock.history.post[1].data as FormData).get('bundle')).toBeInstanceOf(File)
    await connectorService.remove('gcs', '1.0.0')
    expect(mock.history.delete[0].params).toEqual({ version: '1.0.0' })
  })

  it('reads the catalog with direct download URLs', async () => {
    mock.onGet('/connectors/catalog').reply(200, { configured: true, error: null, generatedAt: '2026-12-11T00:00:00Z',
      entries: [{ id: 'gcs', version: '1.0.0', apiVersion: '1.1', displayName: 'GCS', sha256: 'a'.repeat(64), sizeBytes: 1,
        signerKeyId: 'release', compatible: true, installed: false, descriptor,
        downloadUrl: 'https://github.com/o/r/releases/download/v1.0.0/gcs-1.0.0.connector.zip' }] })
    const catalog = await connectorService.getCatalog()
    expect(catalog.entries[0].downloadUrl).toMatch(/^https:\/\/github\.com\//)
  })

  it('takes storage kind and labels from the server, with a fallback for connectors that are not installed', () => {
    expect(isObjectStorage({ connectorId: 'local', storageKind: 'OBJECT' })).toBe(true)
    expect(isObjectStorage({ connectorId: 'custom-nas', storageKind: 'MOUNTED' })).toBe(false)
    expect(isObjectStorage({ connectorId: 'smb', storageKind: null })).toBe(false)
    expect(isObjectStorage({ connectorId: 'gcs', storageKind: null })).toBe(true)
    expect(connectorLabel({ presetName: 'MinIO', connectorId: 's3' })).toBe('MinIO')
    expect(connectorLabel({ presetName: null, connectorId: 'gcs' })).toBe('gcs')
  })
})
