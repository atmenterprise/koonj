import { useState } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { permissionService, type Permission, type PermissionMatrix } from '../../api/services/permissionService'
import type { KoonjRole } from '../../auth/keycloak'
import { ApiPageState } from '../../shared/ui/ApiPageState'
import { Button } from '../../shared/ui/primitives'
import { Card } from '../../shared/ui/layout'

const matrixKey = ['permissions', 'matrix'] as const
/** Fixed to administrators: installing a connector runs its code inside Koonj Server. */
const adminOnly = new Set<Permission>(['PERMISSIONS_MANAGE', 'CONNECTOR_INSTALL'])
const roleNames: Record<KoonjRole, string> = { KOONJ_ADMIN: 'Administrator', KOONJ_OPERATOR: 'Operator', KOONJ_VIEWER: 'Viewer' }

export function RolePermissionSettings() {
  const client = useQueryClient()
  const [drafts, setDrafts] = useState<Partial<Record<KoonjRole, Set<Permission>>>>({})
  const [savedRole, setSavedRole] = useState<KoonjRole>()
  const matrix = useQuery({ queryKey: matrixKey, queryFn: ({ signal }) => permissionService.matrix(signal) })
  const save = useMutation({
    mutationFn: ({ role, grants }: { role: KoonjRole; grants: Set<Permission> }) => permissionService.save(role, [...grants]),
    onSuccess: saved => {
      client.setQueryData<PermissionMatrix>(matrixKey, previous => previous && {
        ...previous, roles: previous.roles.map(role => role.role === saved.role ? saved : role),
      })
      setDrafts(previous => ({ ...previous, [saved.role]: undefined }))
      setSavedRole(saved.role)
      void client.invalidateQueries({ queryKey: ['permissions', 'me'] })
      void client.invalidateQueries({ queryKey: matrixKey })
    },
  })

  if (!matrix.data) return matrix.error ? <ApiPageState loadingLabel="Loading role permissions" error={matrix.error}
    retry={() => void matrix.refetch()} retrying={matrix.isFetching} /> : <ApiPageState loadingLabel="Loading role permissions" />

  const { permissions, roles } = matrix.data

  function toggle(role: KoonjRole, current: Permission[], permission: Permission, granted: boolean) {
    setSavedRole(undefined)
    save.reset()
    setDrafts(previous => {
      const next = new Set(previous[role] ?? current)
      if (granted) next.add(permission)
      else next.delete(permission)
      const changed = next.size !== current.length || current.some(item => !next.has(item))
      return { ...previous, [role]: changed ? next : undefined }
    })
  }

  const pending = roles.filter(role => drafts[role.role])
  return <Card title="Role permissions" flush
    description="Users with several roles receive every permission granted by any of them. Administrator access is fixed."
    footer={<>
      <span role="status" className={save.error ? 'text-error' : savedRole && !pending.length ? 'text-positive' : undefined}>
        {save.error ? save.error.message : pending.length ? `Unsaved changes for ${pending.map(role => roleNames[role.role]).join(' and ')}.`
          : savedRole ? `${roleNames[savedRole]} permissions saved.` : 'Tick a box to grant a permission to that role.'}
      </span>
      <div className="flex flex-wrap gap-2">
        {pending.length > 0 && <Button disabled={save.isPending} onClick={() => { setDrafts({}); save.reset() }}>Discard</Button>}
        {roles.filter(role => role.editable).map(role => <Button key={role.role} variant={drafts[role.role] ? 'primary' : ''}
          disabled={!drafts[role.role] || save.isPending} onClick={() => {
            const grants = drafts[role.role]
            if (grants) save.mutate({ role: role.role, grants })
          }}>Save {roleNames[role.role]}</Button>)}
      </div>
    </>}>
    <div className="overflow-x-auto" role="region" aria-label="Role permission matrix" tabIndex={0}>
      <table className="data-table min-w-[620px]">
        <thead><tr><th scope="col">Permission</th>{roles.map(role =>
          <th key={role.role} scope="col" className="w-[130px] text-center!">
            <span className="inline-flex items-center gap-1.5">{roleNames[role.role]}
              {drafts[role.role] && <span className="size-1.5 rounded-full bg-tone-yellow-fg" title="Unsaved changes" />}</span>
            {!role.editable && <small className="block text-[11px] font-normal">Fixed access</small>}</th>)}</tr></thead>
        <tbody>{permissions.map(permission => <tr key={permission.id}>
          <th scope="row"><span className="block font-medium">{permission.label}</span>
            <small className="block text-xs font-normal text-muted-foreground">{permission.description}</small></th>
          {roles.map(role => {
            const checked = drafts[role.role]?.has(permission.id) ?? role.permissions.includes(permission.id)
            const changed = checked !== role.permissions.includes(permission.id)
            return <td key={role.role} className={changed ? 'bg-tone-yellow-bg/50 text-center' : 'text-center'}>
              <input type="checkbox" checked={checked}
                aria-label={`${roleNames[role.role]} can ${permission.label.toLowerCase()}`}
                disabled={!role.editable || adminOnly.has(permission.id) || save.isPending}
                onChange={event => toggle(role.role, role.permissions, permission.id, event.target.checked)} />
            </td>
          })}
        </tr>)}</tbody>
      </table>
    </div>
  </Card>
}
