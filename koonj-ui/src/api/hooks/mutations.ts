import { mutationOptions, useMutation, useQueryClient, type QueryClient } from '@tanstack/react-query'
import { useActivityNotifications } from '../../shared/notifications/ActivityNotifications'
import { catalogService } from '../services/catalogService'
import { connectionService } from '../services/connectionService'
import { insightsService } from '../services/insightsService'
import { policyService } from '../services/policyService'
import { transferService } from '../services/transferService'
import type { CreateConnectionRequest, PolicyRequest, TransferJobDTO, TransferLimitsRequest } from '../types'
import { count } from '../../shared/ui/primitives'
import { jobHistoryKey, queryKeys } from './queries'

async function invalidateJobsAndCatalog(client: QueryClient, accepted: TransferJobDTO[]) {
  const ids = new Set(accepted.map(job => job.id))
  client.setQueryData<TransferJobDTO[]>(jobHistoryKey, previous =>
    [...accepted, ...(previous ?? []).filter(job => !ids.has(job.id))])

  await Promise.all([
    client.invalidateQueries({ queryKey: queryKeys.files }),
    client.invalidateQueries({ queryKey: queryKeys.jobs }),
    client.invalidateQueries({ queryKey: queryKeys.activeArchives }),
  ])
}

export const archiveMutationOptions = (client: QueryClient, submit = transferService.archiveFiles) => mutationOptions({
  mutationFn: (payload: Parameters<typeof transferService.archiveFiles>[0]) => submit(payload),
  onSuccess: job => invalidateJobsAndCatalog(client, [job]),
})

export const recallMutationOptions = (client: QueryClient, submit = transferService.recallFiles) => mutationOptions({
  mutationFn: (payload: Parameters<typeof transferService.recallFiles>[0]) => submit(payload),
  onSuccess: job => invalidateJobsAndCatalog(client, [job]),
})

export function useArchiveMutation() {
  const { runJob } = useActivityNotifications()
  return useMutation(archiveMutationOptions(useQueryClient(), payload => runJob('Archive', () => transferService.archiveFiles(payload))))
}

export function useArchiveUnusedMutation() {
  const client = useQueryClient()
  const { runJob } = useActivityNotifications()
  return useMutation({
    mutationFn: (payload: Parameters<typeof insightsService.archiveUnused>[0]) => runJob('Archive', () => insightsService.archiveUnused(payload)),
    onSuccess: job => invalidateJobsAndCatalog(client, [job]),
  })
}

export function useRecallMutation() {
  const { runJob } = useActivityNotifications()
  return useMutation(recallMutationOptions(useQueryClient(), payload => runJob('Recall', () => transferService.recallFiles(payload))))
}

export function useRecallNowMutation() {
  const client = useQueryClient()
  const { run } = useActivityNotifications()
  return useMutation({
    mutationFn: (id: string) => run({
      started: 'Recalling file',
      failed: 'Recall did not complete',
      complete: result => result.status === 'RESTORING_GLACIER'
        ? { tone: 'info', title: 'S3 is restoring the file',
            detail: result.estimatedReadyAt ? 'Estimated readiness ' + new Date(result.estimatedReadyAt).toLocaleString() : undefined }
        : { tone: 'success', title: 'File recalled' },
    }, () => transferService.recallNow(id)),
    onSettled: () => Promise.all([
      client.invalidateQueries({ queryKey: queryKeys.files }),
      client.invalidateQueries({ queryKey: queryKeys.jobs }),
    ]),
  })
}

export function useScanMutation() {
  const client = useQueryClient()
  const { runJob } = useActivityNotifications()
  return useMutation({
    mutationFn: (request: string | { id: string; acceptEmpty: boolean }) => runJob('Scan', () => typeof request === 'string'
      ? catalogService.triggerScan(request) : catalogService.triggerScan(request.id, request.acceptEmpty)),
    onSuccess: job => invalidateJobsAndCatalog(client, [job]),
    // Submitting a scan also checks the storage.
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.connectionHealth }),
  })
}

export function useScanSourcesMutation() {
  const client = useQueryClient()
  const { run } = useActivityNotifications()
  return useMutation({
    mutationFn: () => run({
      started: 'Queuing source scans',
      failed: 'Could not queue source scans',
      complete: ({ jobs, existingScanCount, unavailableCount }) => ({
        tone: unavailableCount ? 'error' : jobs.length ? 'success' : 'info',
        title: jobs.length ? `${count(jobs.length)} source ${jobs.length === 1 ? 'scan' : 'scans'} queued`
          : unavailableCount ? 'No sources could be scanned' : existingScanCount ? 'Sources already have queued or active storage jobs' : 'No active sources to scan',
        detail: [
          (jobs.length || unavailableCount) && existingScanCount && `${count(existingScanCount)} with queued or active storage jobs.`,
          unavailableCount && `${count(unavailableCount)} skipped because the storage is unreachable or unexpectedly empty.`,
        ].filter(Boolean).join('\n') || undefined,
      }),
    }, () => catalogService.scanSources()),
    onSuccess: ({ jobs }) => jobs.length ? invalidateJobsAndCatalog(client, jobs)
      : client.invalidateQueries({ queryKey: queryKeys.jobs }),
    onSettled: () => client.invalidateQueries({ queryKey: queryKeys.connectionHealth }),
  })
}

export function invalidateConnections(client: QueryClient) {
  return Promise.all([
    client.invalidateQueries({ queryKey: queryKeys.connections }),
    client.invalidateQueries({ queryKey: queryKeys.catalogLocations }),
  ])
}

/** Checks one connection again, such as after its settings change. */
export async function recheckConnection(client: QueryClient, id: string) {
  await connectionService.checkHealth(id)
  // Marks a check as just started, so the health list is polled quickly.
  client.setQueryData<{ checkedAfter: string }>(queryKeys.connectionCheck, previous => previous && { ...previous })
  await client.invalidateQueries({ queryKey: queryKeys.connectionHealth })
}

export function useDeleteConnection() {
  const client = useQueryClient()
  const { run } = useActivityNotifications()
  return useMutation({ mutationFn: (id: string) => run({
    started: 'Deleting connection',
    failed: 'Could not delete connection',
    complete: () => ({ tone: 'success', title: 'Connection deleted' }),
  }, () => connectionService.deleteConnection(id)),
    onSuccess: () => invalidateConnections(client) })
}

export function useSaveTransferLimits(id: string) {
  const client = useQueryClient()
  const { run } = useActivityNotifications()
  return useMutation({
    mutationFn: (limits: TransferLimitsRequest) => run({ started: 'Saving transfer windows', failed: 'Could not save transfer windows',
      complete: () => ({ tone: 'success', title: 'Transfer windows saved' }) }, () => connectionService.saveTransferLimits(id, limits)),
    onSuccess: () => client.invalidateQueries({ queryKey: queryKeys.transferLimits }),
  })
}

export function useTestConnection() {
  const { run } = useActivityNotifications()
  return useMutation({ mutationFn: (settings: string | CreateConnectionRequest) => run({
    started: 'Testing connection',
    failed: 'Connection test failed',
    complete: health => ({ tone: health.healthy ? 'success' : 'error',
      title: health.healthy ? 'Connection test passed' : 'Connection test failed', detail: health.message }),
  }, () => typeof settings === 'string' ? connectionService.testConnection(settings) : connectionService.testDraft(settings)) })
}

function usePolicyChange<T, R>(messages: { started: string; failed: string; complete: (result: R) => string }, action: (input: T) => Promise<R>) {
  const client = useQueryClient()
  const { run } = useActivityNotifications()
  return useMutation({
    mutationFn: (input: T) => run({ ...messages, complete: result => ({ tone: 'success', title: messages.complete(result) }) }, () => action(input)),
    onSettled: () => Promise.all([
      client.invalidateQueries({ queryKey: queryKeys.policies, predicate: query => query.queryKey[1] !== 'preview' }),
      client.invalidateQueries({ queryKey: queryKeys.jobs }),
    ]),
  })
}

export const useSavePolicy = () => usePolicyChange({ started: 'Saving policy', failed: 'Could not save the policy', complete: () => 'Policy saved' },
  ({ id, settings }: { id?: string; settings: PolicyRequest }) => policyService.savePolicy(settings, id))

export const useEnablePolicy = () => usePolicyChange({ started: 'Updating policy', failed: 'Could not update the policy',
  complete: policy => policy.enabled ? 'Policy turned on' : 'Policy turned off' },
  ({ id, enabled }: { id: string; enabled: boolean }) => policyService.setEnabled(id, enabled))

export const useDeletePolicy = () => usePolicyChange({ started: 'Deleting policy', failed: 'Could not delete the policy', complete: () => 'Policy deleted' },
  (id: string) => policyService.deletePolicy(id))

export const useRunPolicy = () => usePolicyChange({ started: 'Starting policy', failed: 'Could not start the policy', complete: () => 'Policy run started' },
  (id: string) => policyService.runPolicy(id))

export const useStopPolicyRun = () => usePolicyChange({ started: 'Stopping run', failed: 'Could not stop the run',
  complete: run => run.completedAt ? 'Run stopped' : 'Run stops after the current file' },
  (id: string) => policyService.stopRun(id))
