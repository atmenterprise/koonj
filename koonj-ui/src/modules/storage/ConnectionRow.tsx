import { useState } from 'react'
import { useScanMutation, useTestConnection } from '../../api/hooks/mutations'
import { useTransferLimits } from '../../api/hooks/queries'
import { isObjectStorage, connectorLabel } from '../../api/mappers'
import { usePermissions } from '../../auth/WorkspacePermissions'
import type { StorageConnectionDTO } from '../../api/types'
import type { Navigate } from '../../shared/ui/feedback'
import { Badge, Button, Icon } from '../../shared/ui/primitives'
import { ConnectorIcon, hasBrandMark } from '../../shared/ui/ConnectorIcon'
import { TransferLimits } from './TransferLimits'
import { describeCurrent } from './transferWindows'
import { authModes, identityModes } from './storageAuthentication'

/** Labels for common connector options. Others show their name. */
const optionLabels: Record<string, string> = {
  region: 'Region', prefix: 'Object prefix', pathStyle: 'Path-style access', projectId: 'Project ID',
}

export const connectionDetailsId = (connection: StorageConnectionDTO) => 'connection-details-' + connection.id

export function ConnectionName({ connection }: { connection: StorageConnectionDTO }) {
  const cloud = isObjectStorage(connection)
  return <div className="connection-row-name">
    <span className={`icon-tile ${cloud && !hasBrandMark(connection.connectorId, connection.preset) ? 'blue' : 'neutral'}`}>
      <ConnectorIcon connectorId={connection.connectorId} preset={connection.preset} kind={cloud ? 'OBJECT' : 'MOUNTED'} size={16} /></span>
    <div><strong>{connection.name}</strong><small>{connectorLabel(connection)}</small></div>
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
  const cloud = isObjectStorage(connection)
  const windows = useTransferLimits()
  const [editingWindows, setEditingWindows] = useState(false)
  const limits = windows.data?.find(item => item.connectionId === connection.id)
  const current = limits && describeCurrent(limits)

  return <tr id={connectionDetailsId(connection)} className="connection-row-details details-row" role="row" hidden={!expanded}>
    <td colSpan={5}>
      {expanded && <div className="connection-details">
        <dl className="live-metadata">
          <div><dt>Connector</dt><dd>{connection.connectorId ?? 'Unknown'}{connection.storageKind ? ''
            : ' (not installed)'}</dd></div>
          <div><dt>Authentication</dt><dd>{authModes[connection.authMode]}
            {connection.identityMode && ` · ${identityModes[connection.identityMode] ?? connection.identityMode}`}</dd></div>
          {cloud && <div><dt>Endpoint URL</dt><dd>{connection.endpointUrl ?? 'Provider default'}</dd></div>}
          {current && <div><dt>Bulk transfers</dt><dd><Badge dot tone={current.tone}>{current.label}</Badge></dd></div>}
          {Object.entries(connection.options ?? {}).map(([name, value]) => <div key={name}>
            <dt>{optionLabels[name] ?? name}</dt>
            <dd>{typeof value === 'boolean' ? (value ? 'Enabled' : 'Disabled') : String(value)}</dd>
          </div>)}
        </dl>
        <div className="row-actions">
          {can('CATALOG_VIEW') && <Button onClick={() => navigate('/explorer?' + new URLSearchParams({ endpoint: connection.id }))}>Browse Catalog</Button>}
          {onEdit && <>
            <Button icon="scan" disabled={scan.isPending || !connection.active} onClick={() => scan.mutate(connection.id)}>
              {scan.isPending ? 'Submitting…' : 'Scan Now'}</Button>
            <Button disabled={test.isPending} onClick={() => test.mutate(connection.id)}>
              {test.isPending ? 'Testing…' : 'Test Connection'}</Button>
            <Button icon="clock" disabled={!windows.isSuccess} onClick={() => setEditingWindows(true)}>Transfer windows</Button>
          </>}
          {onDelete && <Button variant="danger" onClick={onDelete}>Delete</Button>}
        </div>
        {editingWindows && <TransferLimits connection={connection} limits={limits} onClose={() => setEditingWindows(false)} />}
        {test.data && <p className={test.data.healthy ? 'connection-feedback' : 'connection-feedback connection-feedback-error'} role="status">
          {test.data.message}
        </p>}
      </div>}
    </td>
  </tr>
}
