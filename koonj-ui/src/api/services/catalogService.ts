import { apiClient } from '../client'
import type { ArchiveActivityDTO, BundleEntryDTO, CatalogFavorite, CatalogFavoriteTarget, CatalogLocationDTO, CatalogMetadataEntry, CatalogMetadataWriteRequest,
  CatalogParams, FileAttributesDTO, FileMovementDTO, PageResponse, PaginatedFileResponse, ScanSourcesDTO, TransferJobDTO } from '../types'

// The server checks the storage before it accepts a scan, and waits up to 20 seconds for it.
const scanTimeout = 30_000

export const catalogService = {
  async getFavorites(signal?: AbortSignal) {
    return (await apiClient.get<CatalogFavorite[]>('/catalog/favorites', { signal })).data
  },
  async setFavorite(request: CatalogFavoriteTarget & { favorite: boolean }) {
    await apiClient.put('/catalog/favorites', request)
  },
  async getMetadata(connectionId: string, signal?: AbortSignal) {
    return (await apiClient.get<CatalogMetadataEntry[]>(`/catalog/locations/${connectionId}/metadata`, { signal })).data
  },
  async saveMetadata(connectionId: string, request: CatalogMetadataWriteRequest, signal?: AbortSignal) {
    await apiClient.put(`/catalog/locations/${connectionId}/metadata`, request, { signal })
  },
  async getLocations(signal?: AbortSignal) {
    return (await apiClient.get<CatalogLocationDTO[]>('/catalog/locations', { signal })).data
  },
  async getActiveArchives(connectionId: string, signal?: AbortSignal) {
    return (await apiClient.get<ArchiveActivityDTO[]>(`/catalog/locations/${connectionId}/active-archives`, { signal })).data
  },
  async getFiles(params: CatalogParams = {}, signal?: AbortSignal) {
    return (await apiClient.get<PaginatedFileResponse>('/catalog/files', { params, signal })).data
  },
  async getFileAttributes(fileId: string, signal?: AbortSignal) {
    return (await apiClient.get<FileAttributesDTO>(`/catalog/files/${fileId}/attributes`, { signal })).data
  },
  async getFileContents(fileId: string, page: number, signal?: AbortSignal) {
    return (await apiClient.get<PageResponse<BundleEntryDTO>>(`/catalog/files/${fileId}/contents`, { params: { page, size: 50 }, signal })).data
  },
  async getLineage(connectionId: string, path: string, page: number, signal?: AbortSignal) {
    return (await apiClient.get<PageResponse<FileMovementDTO>>(`/catalog/locations/${connectionId}/lineage`,
      { params: { path, page }, signal })).data
  },
  async getLineageReport(connectionId: string, path: string) {
    return (await apiClient.get<Blob>(`/catalog/locations/${connectionId}/lineage/report`,
      { params: { path }, responseType: 'blob', timeout: 0, headers: { Accept: 'text/csv' } })).data
  },
  /** acceptEmpty confirms that the storage may be empty, which clears its catalog. */
  async triggerScan(connectionId: string, acceptEmpty = false) {
    return (await apiClient.post<TransferJobDTO>(`/catalog/scan/${connectionId}`, undefined,
      { params: acceptEmpty ? { acceptEmpty } : undefined, timeout: scanTimeout })).data
  },
  async scanSources() {
    return (await apiClient.post<ScanSourcesDTO>('/catalog/scan/sources', undefined, { timeout: scanTimeout })).data
  },
}
