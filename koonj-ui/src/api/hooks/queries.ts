import { keepPreviousData, queryOptions, useQuery, useQueryClient } from '@tanstack/react-query'
import { catalogTablePage, isActiveJob, isActiveRun } from '../mappers'
import { catalogService } from '../services/catalogService'
import { connectionService } from '../services/connectionService'
import { connectorService } from '../services/connectorService'
import { transferService } from '../services/transferService'
import { insightsService } from '../services/insightsService'
import { policyService } from '../services/policyService'
import { managementService } from '../services/managementService'
import type { ArchivePreviewParams, CatalogParams, ConnectionHealthStatusDTO, InsightFilesParams, InsightsParams, InsightsRows, PageResponse, PolicyDefinition, PolicyScheduleSettings, TransferJobDTO } from '../types'

export const queryKeys = {
  connections: ['connections'] as const,
  transferLimits: ['transfer-limits'] as const,
  connectionHealth: ['connection-health'] as const,
  connectionCheck: ['connection-check'] as const,
  catalogLocations: ['catalog', 'locations'] as const,
  activeArchives: ['catalog', 'active-archives'] as const,
  files: ['catalog', 'files'] as const,
  jobs: ['transfers', 'jobs'] as const,
  temperaturePolicy: ['management', 'temperature-policy'] as const,
  connectors: ['connectors'] as const,
  policies: ['policies'] as const,
}

/** Connector descriptors for this project. They drive the connection form. */
export function useConnectors(enabledOnly = false) {
  return useQuery({ queryKey: [...queryKeys.connectors, { enabledOnly }], staleTime: 60_000,
    meta: { errorTitle: 'Could not load storage connectors' },
    queryFn: ({ signal }) => connectorService.getProjectConnectors(enabledOnly, signal) })
}

export function useConnections() {
  return useQuery({ queryKey: queryKeys.connections, meta: { errorTitle: 'Could not load storage connections' },
    queryFn: ({ signal }) => connectionService.getConnections(signal) })
}

/** Refreshed each minute, because what applies changes with the clock. */
export function useTransferLimits() {
  return useQuery({ queryKey: queryKeys.transferLimits, refetchInterval: 60_000, meta: { errorTitle: 'Could not load transfer windows' },
    queryFn: ({ signal }) => connectionService.getTransferLimits(signal) })
}

export function useStorageLocations() {
  return useQuery({
    queryKey: ['connections', 'status-locations'],
    queryFn: ({ signal }) => connectionService.getStatusLocations(signal),
    meta: { errorTitle: 'Could not load storage locations' },
  })
}

export function useTemperaturePolicy() {
  return useQuery({ queryKey: queryKeys.temperaturePolicy,
    queryFn: ({ signal }) => managementService.getTemperaturePolicy(signal),
    meta: { errorTitle: 'Could not load the temperature policy' } })
}

export function connectionStatusOptions(id: string, active: boolean) {
  return queryOptions({
    queryKey: ['connection-status', id], enabled: active,
    queryFn: ({ signal }) => connectionService.getStatus(id, signal),
    refetchOnMount: 'always', refetchOnWindowFocus: false, retry: false,
    meta: { inlineError: true },
  })
}

/** Asks the server to check the connections, once each time the project is opened. */
export function useConnectionCheck(enabled = true) {
  return useQuery({ queryKey: queryKeys.connectionCheck, enabled, staleTime: Infinity, gcTime: Infinity,
    refetchOnReconnect: false, meta: { inlineError: true }, queryFn: () => connectionService.checkHealth() })
}

/** Polls quickly while a check or scan is likely to change the result, and often enough to notice a recovery. */
export function healthPollingInterval(statuses: ConnectionHealthStatusDTO[] | undefined, checkStarted: number, now = Date.now()) {
  if (now - checkStarted < 30_000) return 3000
  if (statuses?.some(status => status.scanning)) return 5000
  return statuses?.some(status => status.state === 'OFFLINE' || status.state === 'EMPTY') ? 15_000 : 60_000
}

export function useConnectionHealth(enabled = true) {
  const client = useQueryClient()
  return useQuery({ queryKey: queryKeys.connectionHealth, enabled, meta: { inlineError: true },
    queryFn: ({ signal }) => connectionService.getHealth(signal),
    refetchInterval: query => healthPollingInterval(query.state.data,
      client.getQueryState(queryKeys.connectionCheck)?.dataUpdatedAt ?? 0) })
}

export function useStorageUsage() {
  return useQuery({
    queryKey: [...queryKeys.files, 'storage-usage'],
    queryFn: ({ signal }) => connectionService.getUsage(signal),
    meta: { errorTitle: 'Could not load storage usage' },
  })
}

// Insights sit under the files key so that a finished scan, archive or recall refreshes them.
export function useInsightsSummary(params: InsightsParams, enabled = true) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'summary', params], enabled, staleTime: 30_000,
    placeholderData: keepPreviousData, meta: { errorTitle: 'Could not load stale data' },
    queryFn: ({ signal }) => insightsService.getSummary(params, signal) })
}

export function useInsightsHeatmap(params: InsightsParams & { rows: InsightsRows }) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'heatmap', params], staleTime: 30_000,
    placeholderData: keepPreviousData, meta: { errorTitle: 'Could not load the data age heatmap' },
    queryFn: ({ signal }) => insightsService.getHeatmap(params, signal) })
}

export function useInsightFolders(params: InsightsParams) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'folders', params], staleTime: 30_000,
    placeholderData: keepPreviousData, meta: { inlineError: true },
    queryFn: ({ signal }) => insightsService.getFolders(params, signal) })
}

export function useInsightsTrend(params: Omit<InsightsParams, 'folder'>) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'trend', params], staleTime: 300_000,
    placeholderData: keepPreviousData, meta: { inlineError: true },
    queryFn: ({ signal }) => insightsService.getTrend(params, signal) })
}

export function useAccessTimes(staleDays: number, enabled = true) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'access-times', staleDays], enabled, staleTime: 30_000,
    meta: { errorTitle: 'Could not check access times' },
    queryFn: ({ signal }) => insightsService.getAccessTimes(staleDays, signal) })
}

export function useArchivePreview(params: ArchivePreviewParams, enabled = true) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'archive-preview', params], enabled,
    placeholderData: keepPreviousData, meta: { inlineError: true },
    queryFn: ({ signal }) => insightsService.getArchivePreview(params, signal) })
}

export function useInsightFiles(params: InsightFilesParams) {
  return useQuery({ queryKey: [...queryKeys.files, 'insights', 'files', params], staleTime: 30_000,
    placeholderData: keepPreviousData, meta: { errorTitle: 'Could not load stale files' },
    queryFn: ({ signal }) => insightsService.getFiles(params, signal) })
}

export function useCatalogLocations(enabled = true) {
  return useQuery({ queryKey: queryKeys.catalogLocations, enabled, meta: { errorTitle: 'Could not load catalog locations' },
    queryFn: ({ signal }) => catalogService.getLocations(signal) })
}

export function useActiveArchives(connectionId?: string) {
  return useQuery({ queryKey: [...queryKeys.activeArchives, connectionId], enabled: !!connectionId,
    queryFn: ({ signal }) => catalogService.getActiveArchives(connectionId!, signal), refetchInterval: 2000,
    meta: { errorTitle: 'Could not load active archives' } })
}

export function useCatalogFiles(params: CatalogParams, enabled = true) {
  return useQuery({ queryKey: [...queryKeys.files, params], enabled,
    meta: { errorTitle: 'Could not load catalog files' },
    queryFn: ({ signal }) => catalogService.getFiles(params, signal), select: catalogTablePage })
}

export function useCatalogFileAttributes(fileId?: string) {
  return useQuery({ queryKey: [...queryKeys.files, 'attributes', fileId], enabled: !!fileId, retry: false,
    meta: { errorTitle: 'Could not load file attributes from storage' },
    queryFn: ({ signal }) => catalogService.getFileAttributes(fileId!, signal) })
}

/** The files inside a compressed archive. */
export function useFileContents(fileId: string, page: number) {
  return useQuery({ queryKey: [...queryKeys.files, 'contents', fileId, page], placeholderData: keepPreviousData,
    meta: { errorTitle: 'Could not load archive contents' },
    queryFn: ({ signal }) => catalogService.getFileContents(fileId, page, signal) })
}

async function collectPages<T extends { id: string }>(read: (page: number) => Promise<PageResponse<T>>) {
  const first = await read(0)
  const records = [...first.content]
  for (let page = 1; page < first.totalPages; page++) records.push(...(await read(page)).content)
  return [...new Map(records.map(record => [record.id, record])).values()]
}

export function useCatalogSnapshot(connectionId?: string, enabled = true) {
  return useQuery({ queryKey: [...queryKeys.files, 'snapshot', connectionId], enabled, staleTime: 30_000,
    meta: { errorTitle: 'Could not load catalog files' },
    queryFn: ({ signal }) => collectPages(page => catalogService.getFiles({ connectionId, page, size: 200 }, signal)) })
}

export function jobPollingInterval(jobs: TransferJobDTO[] | undefined) {
  return jobs?.some(isActiveJob) ? 3000 : false
}

export const jobHistoryKey = [...queryKeys.jobs, 'history'] as const

export const transferJobsOptions = queryOptions({
  queryKey: jobHistoryKey,
  meta: { errorTitle: 'Could not load activity' },
  queryFn: async ({ signal, client, queryKey }) => {
    const jobs = await collectPages(page => transferService.getJobs({ page, size: 200 }, signal))
    const previous = client.getQueryData<TransferJobDTO[]>(queryKey)
    if (previous && !signal.aborted) {
      const active = new Set(previous.filter(isActiveJob).map(job => job.id))
      if (jobs.some(job => !isActiveJob(job) && active.has(job.id))) {
        void client.invalidateQueries({ queryKey: queryKeys.files })
      }
    }
    return jobs
  },
  refetchInterval: query => jobPollingInterval(query.state.data),
  refetchIntervalInBackground: true,
})

export function useTransferJobs(enabled = true, watchForNewJobs = false) {
  return useQuery({ ...transferJobsOptions, enabled,
    refetchInterval: query => jobPollingInterval(query.state.data) || (watchForNewJobs ? 15_000 : false) })
}

/** Often while a run is active, and otherwise often enough to notice one that starts on schedule. */
const policyPollingInterval = (active?: boolean) => active ? 3000 : 15_000

export function usePolicies() {
  return useQuery({ queryKey: [...queryKeys.policies, 'list'], meta: { errorTitle: 'Could not load automation policies' },
    queryFn: ({ signal }) => policyService.getPolicies(signal),
    refetchInterval: query => policyPollingInterval(query.state.data?.some(policy => isActiveRun(policy.lastRun))) })
}

export function usePolicyRuns(params: { policyId?: string; page: number; size: number }, enabled = true) {
  return useQuery({ queryKey: [...queryKeys.policies, 'runs', params], enabled, placeholderData: keepPreviousData,
    meta: { errorTitle: 'Could not load policy runs' },
    queryFn: ({ signal }) => policyService.getRuns(params, signal),
    refetchInterval: query => policyPollingInterval(query.state.data?.content.some(isActiveRun)) })
}

export function usePolicyRun(id: string) {
  return useQuery({ queryKey: [...queryKeys.policies, 'run', id], meta: { inlineError: true },
    queryFn: ({ signal }) => policyService.getRun(id, signal),
    refetchInterval: query => isActiveRun(query.state.data?.run) ? 3000 : false })
}

export function usePolicyChannels() {
  return useQuery({ queryKey: [...queryKeys.policies, 'channels'], meta: { inlineError: true },
    queryFn: ({ signal }) => policyService.getChannels(signal) })
}

/** What a policy would do now. It is never reused, because someone may approve a purge from it. */
export function usePolicyPreview(settings: (PolicyScheduleSettings & { definition: PolicyDefinition }) | undefined) {
  return useQuery({ queryKey: [...queryKeys.policies, 'preview', settings], enabled: !!settings, gcTime: 0, retry: false,
    refetchOnWindowFocus: false, meta: { inlineError: true },
    queryFn: ({ signal }) => policyService.preview(settings!, signal) })
}
