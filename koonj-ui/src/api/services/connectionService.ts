import { apiClient } from '../client'
import type { AuthOptions, ConnectionHealthDTO, ConnectionHealthStatusDTO, CreateConnectionRequest, StorageConnectionDTO, StorageCredentialInput, StorageLocationStatusDTO, StorageUsageDTO, TransferLimitsDTO, TransferLimitsRequest } from '../types'

export const connectionService = {
  async getAuthOptions(signal?: AbortSignal) {
    return (await apiClient.get<AuthOptions>('/connections/auth-options', { signal })).data
  },
  async getAwsExternalId(roleArn: string) {
    return (await apiClient.get<{ externalId: string }>('/connections/aws-external-id', { params: { roleArn } })).data
  },
  async getConnections(signal?: AbortSignal) {
    return (await apiClient.get<StorageConnectionDTO[]>('/connections', { signal })).data
  },
  async getStatusLocations(signal?: AbortSignal) {
    return (await apiClient.get<StorageLocationStatusDTO[]>('/connections/locations', { signal })).data
  },
  async getStatus(id: string, signal?: AbortSignal) {
    return (await apiClient.get<ConnectionHealthDTO>(`/connections/${id}/status`, { signal })).data
  },
  async getHealth(signal?: AbortSignal) {
    return (await apiClient.get<ConnectionHealthStatusDTO[]>('/connections/health', { signal })).data
  },
  /** Starts a check. Results in the health list are current once checked at or after the returned time. */
  async checkHealth(connectionId?: string) {
    return (await apiClient.post<{ checkedAfter: string }>('/connections/health/check', undefined, { params: { connectionId } })).data
  },
  async getUsage(signal?: AbortSignal) {
    return (await apiClient.get<StorageUsageDTO>('/connections/usage', { signal })).data
  },
  async createConnection(payload: CreateConnectionRequest, signal?: AbortSignal) {
    return (await apiClient.post<StorageConnectionDTO>('/connections', payload, { signal })).data
  },
  async updateConnection(id: string, payload: CreateConnectionRequest, signal?: AbortSignal) {
    return (await apiClient.put<StorageConnectionDTO>(`/connections/${id}`, payload, { signal })).data
  },
  async getTransferLimits(signal?: AbortSignal) {
    return (await apiClient.get<TransferLimitsDTO[]>('/connections/transfer-limits', { signal })).data
  },
  async saveTransferLimits(id: string, limits: TransferLimitsRequest) {
    return (await apiClient.put<TransferLimitsDTO>(`/connections/${id}/transfer-limits`, limits)).data
  },
  async rotateCredential(id: string, input: StorageCredentialInput) {
    return (await apiClient.put<StorageConnectionDTO>(`/connections/${id}/credentials`, input)).data
  },
  async deleteConnection(id: string, signal?: AbortSignal) {
    await apiClient.delete(`/connections/${id}`, { signal })
  },
  async testConnection(id: string, signal?: AbortSignal) {
    return (await apiClient.post<ConnectionHealthDTO>(`/connections/${id}/test`, undefined, { signal })).data
  },
  async testDraft(payload: CreateConnectionRequest, signal?: AbortSignal) {
    return (await apiClient.post<ConnectionHealthDTO>('/connections/test', payload, { signal })).data
  },
}
