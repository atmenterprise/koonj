import { apiClient } from '../client'
import type { InsightFilesParams, InsightsHeatmapDTO, InsightsParams, InsightsRows, InsightsSummaryDTO, PaginatedFileResponse } from '../types'

export const insightsService = {
  async getSummary(params: InsightsParams, signal?: AbortSignal) {
    return (await apiClient.get<InsightsSummaryDTO>('/insights/summary', { params, signal })).data
  },
  async getHeatmap(params: InsightsParams & { rows: InsightsRows }, signal?: AbortSignal) {
    return (await apiClient.get<InsightsHeatmapDTO>('/insights/heatmap', { params, signal })).data
  },
  async getFiles(params: InsightFilesParams, signal?: AbortSignal) {
    return (await apiClient.get<PaginatedFileResponse>('/insights/files', { params, signal })).data
  },
}
