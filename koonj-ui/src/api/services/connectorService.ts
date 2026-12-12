import { apiClient } from '../client'
import type { ConnectorCatalogDTO, ConnectorOverviewDTO, InstalledConnectorDTO, ProjectConnectorDTO } from '../types'

/** Installs download, verify and unpack a bundle that can be tens of MB, so they outlast the default timeout. */
const installTimeout = 10 * 60_000

export const connectorService = {
  /** Connectors this project can see. With enabledOnly, only those usable for new connections. */
  async getProjectConnectors(enabledOnly: boolean, signal?: AbortSignal) {
    return (await apiClient.get<ProjectConnectorDTO[]>('/connectors', { params: { enabledOnly }, signal })).data
  },
  async setEnabled(id: string, enabled: boolean, pinnedVersion: string | null = null) {
    return (await apiClient.put<ProjectConnectorDTO>(`/connectors/${encodeURIComponent(id)}/enabled`,
      { enabled, pinnedVersion })).data
  },
  /** Every bundle in the signed catalog, with direct download URLs. */
  async getCatalog(signal?: AbortSignal) {
    return (await apiClient.get<ConnectorCatalogDTO>('/connectors/catalog', { signal })).data
  },
  async getOverview(signal?: AbortSignal) {
    return (await apiClient.get<ConnectorOverviewDTO>('/admin/connectors', { signal })).data
  },
  async install(id: string, version?: string) {
    return (await apiClient.post<InstalledConnectorDTO>('/admin/connectors', { id, version }, { timeout: installTimeout })).data
  },
  async upload(bundle: File) {
    const form = new FormData()
    form.append('bundle', bundle)
    // Axios would serialise FormData as JSON under the client's default content type.
    return (await apiClient.post<InstalledConnectorDTO>('/admin/connectors', form,
      { headers: { 'Content-Type': 'multipart/form-data' }, timeout: installTimeout })).data
  },
  async upgrade(id: string, version?: string) {
    return (await apiClient.post<InstalledConnectorDTO>(`/admin/connectors/${encodeURIComponent(id)}/upgrade`,
      undefined, { params: version ? { version } : undefined, timeout: installTimeout })).data
  },
  async remove(id: string, version?: string) {
    await apiClient.delete(`/admin/connectors/${encodeURIComponent(id)}`, { params: version ? { version } : undefined })
  },
}
