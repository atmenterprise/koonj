import { apiClient } from '../client'
import type { PageParams, PageResponse, PolicyChannelDTO, PolicyDefinition, PolicyDTO, PolicyPreviewDTO, PolicyRequest, PolicyRunDetailsDTO, PolicyRunDTO, PolicyScheduleSettings } from '../types'

const base = '/policies'
export const policyService = {
  async getPolicies(signal?: AbortSignal) {
    return (await apiClient.get<PolicyDTO[]>(base, { signal })).data
  },
  async savePolicy(settings: PolicyRequest, id?: string) {
    return (await (id ? apiClient.put<PolicyDTO>(`${base}/${id}`, settings) : apiClient.post<PolicyDTO>(base, settings))).data
  },
  async setEnabled(id: string, enabled: boolean) {
    return (await apiClient.post<PolicyDTO>(`${base}/${id}/enabled`, { enabled })).data
  },
  async deletePolicy(id: string) {
    await apiClient.delete(`${base}/${id}`)
  },
  async runPolicy(id: string) {
    return (await apiClient.post<PolicyRunDTO>(`${base}/${id}/run`)).data
  },
  async preview(settings: PolicyScheduleSettings & { definition: PolicyDefinition }, signal?: AbortSignal) {
    return (await apiClient.post<PolicyPreviewDTO>(`${base}/preview`, settings, { signal })).data
  },
  async getChannels(signal?: AbortSignal) {
    return (await apiClient.get<PolicyChannelDTO[]>(`${base}/channels`, { signal })).data
  },
  async getRuns(params: PageParams & { policyId?: string }, signal?: AbortSignal) {
    return (await apiClient.get<PageResponse<PolicyRunDTO>>(`${base}/runs`, { params, signal })).data
  },
  async getRun(id: string, signal?: AbortSignal) {
    return (await apiClient.get<PolicyRunDetailsDTO>(`${base}/runs/${id}`, { signal })).data
  },
  async stopRun(id: string) {
    return (await apiClient.post<PolicyRunDTO>(`${base}/runs/${id}/stop`)).data
  },
}
