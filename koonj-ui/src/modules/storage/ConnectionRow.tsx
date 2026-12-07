import { useScanMutation, useTestConnection } from '../../api/hooks/mutations'
import { isObjectStorage } from '../../api/mappers'
import { usePermissions } from '../../auth/WorkspacePermissions'
import type { StorageConnectionDTO } from '../../api/types'
import type { Navigate } from '../../shared/ui/feedback'
import { Button, Icon } from '../../shared/ui/primitives'
import { providers } from './StorageConnectivity'
import { authModes } from './storageAuthentication'

export const connectionDetailsId = (connection: StorageConnectionDTO) => 'connection-details-' + connection.id

export function ConnectionName({ connection }: { connection: StorageConnectionDTO }) {
  const cloud = isObjectStorage(connection.providerType)
  return <div className="connection-row-name">
    <span className={`icon-tile ${cloud ? 'blue' : 'neutral'}`}><Icon name={cloud ? 'cloud' : 'drive'} size={16} /></span>
    <div><strong>{connection.name}</strong><small>{providers[connection.providerType]}</small></div>
  </div>
}

export function ConnectionActions({ connection, expanded, onToggle, onEdit }: {
  connection: StorageConnectionDTO; expanded: boolean; onToggle: () => void; onEdit?: () => void
}) {
  return <div className="row-actions">
    {onEdit && <Button size="sm" onClick={onEdit} aria-label={`Edit ${connection.name}`}>Edit</Button>}
    <Button size="sm" variant="quiet" icon={expanded ? 'down' : 'chevron'} aria-expanded={expanded} aria-controls={connectionDetailsId(connection)}
      aria-label={`Details for ${connection.name}`} onClick={onToggle}>Details</Button>
  </div>
}

/** Always mounted so test results survive collapsing the row, as before. */
export function ConnectionDetailsRow({ connection, navigate, expanded, onEdit, onDelete }: {
  connection: StorageConnectionDTO; navigate: Navigate; expanded: boolean; onEdit?: () => void; onDelete?: () => void
}) {
  const scan = useScanMutation()
  const test = useTestConnection()
  const { can } = usePermissions()
  const cloud = isObjectStorage(connection.providerType)

  return <tr id={connectionDetailsId(connection)} className="connection-row-details details-row" role="row" hidden={!expanded}>
    <td colSpan={5}>
      {expanded && <div className="connection-details">
        <dl className="live-metadata">
          <div><dt>Authentication</dt><dd>{authModes[connection.authMode]}</dd></div>
          {cloud && <>
            <div><dt>Endpoint URL</dt><dd>{connection.endpointUrl ?? 'Provider default'}</dd></div>
            <div><dt>Region</dt><dd>{connection.region ?? 'Provider default'}</dd></div>
            {connection.objectPrefix && <div><dt>Object prefix</dt><dd>{connection.objectPrefix}</dd></div>}
            <div><dt>Path-style access</dt><dd>{connection.pathStyleAccessEnabled ? 'Enabled' : 'Disabled'}</dd></div>
          </>}
        </dl>
        <div className="row-actions">
          {can('CATALOG_VIEW') && <Button onClick={() => navigate('/explorer?' + new URLSearchParams({ endpoint: connection.id }))}>Browse Catalog</Button>}
          {onEdit && <>
            <Button icon="scan" disabled={scan.isPending || !connection.active} onClick={() => scan.mutate(connection.id)}>
              {scan.isPending ? 'Submitting…' : 'Scan Now'}</Button>
            <Button disabled={test.isPending} onClick={() => test.mutate(connection.id)}>
              {test.isPending ? 'Testing…' : 'Test Connection'}</Button>
          </>}
          {onDelete && <Button variant="danger" onClick={onDelete}>Delete</Button>}
        </div>
        {test.data && <p className={test.data.healthy ? 'connection-feedback' : 'connection-feedback connection-feedback-error'} role="status">
          {test.data.message}
        </p>}
      </div>}
    </td>
  </tr>
}
