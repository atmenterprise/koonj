import { apiClient } from '../client'
import type { AccessTimesDTO, ArchivePreviewDTO, ArchivePreviewParams, ArchiveUnusedRequest, InsightFilesParams, InsightFilter, InsightFoldersDTO, InsightsHeatmapDTO, InsightsParams, InsightsRows, InsightsSummaryDTO, PaginatedFileResponse, TransferJobDTO, TrendPointDTO } from '../types'

export const insightsService = {
  async getSummary(params: InsightsParams, signal?: AbortSignal) {
    return (await apiClient.get<InsightsSummaryDTO>('/insights/summary', { params, signal })).data
  },
  async getHeatmap(params: InsightsParams & { rows: InsightsRows }, signal?: AbortSignal) {
    return (await apiClient.get<InsightsHeatmapDTO>('/insights/heatmap', { params, signal })).data
  },
  async getFolders(params: InsightsParams, signal?: AbortSignal) {
    return (await apiClient.get<InsightFoldersDTO>('/insights/folders', { params, signal })).data
  },
  async getTrend(params: Omit<InsightsParams, 'folder'>, signal?: AbortSignal) {
    return (await apiClient.get<TrendPointDTO[]>('/insights/trend', { params, signal })).data
  },
  async exportFiles(params: InsightFilter) {
    return (await apiClient.get<Blob>('/insights/files/export',
      { params, responseType: 'blob', timeout: 0, headers: { Accept: 'text/csv' } })).data
  },
  async getAccessTimes(staleDays: number, signal?: AbortSignal) {
    return (await apiClient.get<AccessTimesDTO[]>('/insights/access-times', { params: { staleDays }, signal })).data
  },
  async getArchivePreview(params: ArchivePreviewParams, signal?: AbortSignal) {
    return (await apiClient.get<ArchivePreviewDTO[]>('/insights/archive-preview', { params, signal })).data
  },
  async archiveUnused(payload: ArchiveUnusedRequest) {
    return (await apiClient.post<TransferJobDTO>('/insights/archive', payload)).data
  },
  async getFiles(params: InsightFilesParams, signal?: AbortSignal) {
    return (await apiClient.get<PaginatedFileResponse>('/insights/files', { params, signal })).data
  },
}
