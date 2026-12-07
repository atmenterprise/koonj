import { useState } from 'react'
import { FavoriteButton } from '../catalog/FavoriteButton'
import { favoriteHref, favoriteKey, useCatalogFavorites } from '../catalog/catalogFavorites'
import { cn } from '../../lib/utils'
import { LoadingRows, type Navigate } from '../../shared/ui/feedback'
import { Card, EmptyState, linkHandler, toneSoft } from '../../shared/ui/layout'
import { Button, Icon, count } from '../../shared/ui/primitives'

const pageSize = 6

/** Pinned folders and files from the Catalog, shown as cards. */
export function QuickAccess({ navigate }: { navigate: Navigate }) {
  const { favorites, change } = useCatalogFavorites()
  const [requestedPage, setPage] = useState(0)
  const saved = favorites.data ?? []
  const ordered = [...saved.filter(item => item.scope === 'FOLDER'), ...saved.filter(item => item.scope === 'FILE')]
  const totalPages = Math.max(1, Math.ceil(ordered.length / pageSize))
  const page = Math.min(requestedPage, totalPages - 1)
  const start = page * pageSize
  const entries = ordered.slice(start, start + pageSize)

  return <Card title="Pinned" description="Folders and files you starred in the Catalog."
    actions={totalPages > 1 && <div className="flex items-center gap-1">
      <span className="mr-1 text-xs text-muted-foreground tabular-nums" aria-live="polite">{count(start + 1)}–{count(start + entries.length)} of {count(ordered.length)}</span>
      <Button size="sm" disabled={!page} onClick={() => setPage(page - 1)}>Previous</Button>
      <Button size="sm" disabled={page + 1 === totalPages} onClick={() => setPage(page + 1)}>Next</Button>
    </div>}>
    {favorites.isError ? <div className="flex items-center justify-between gap-3 text-[13px] text-error">
      <span>Favorites could not be loaded.</span>
      <Button size="sm" icon="retry" disabled={favorites.isFetching} onClick={() => void favorites.refetch()}>Retry</Button>
    </div> : favorites.isPending ? <LoadingRows label="Loading favorites" />
      : !entries.length ? <EmptyState icon="star" title="Nothing pinned yet" className="py-6"
        action={<Button size="sm" icon="folder" onClick={() => navigate('/explorer')}>Browse catalog</Button>}>
        Star a folder or file in the Catalog to pin it here.
      </EmptyState>
      : <ul className="grid grid-cols-[repeat(auto-fill,minmax(min(100%,220px),1fr))] gap-3">{entries.map(item => {
        const name = item.path.replace(/\/+$/, '').split('/').at(-1) || item.path
        const href = favoriteHref(item)
        const folder = item.scope === 'FOLDER'
        return <li key={favoriteKey(item)} className="group relative rounded-lg border border-border bg-surface transition-[border-color,box-shadow] hover:border-ring hover:shadow-xs">
          <a href={href} title={item.connectionName + ' · ' + item.path} onClick={linkHandler(href, navigate)} className="grid gap-3 p-3 pr-10">
            <span className={cn('grid size-8 place-items-center rounded-lg ring-1', toneSoft[folder ? 'yellow' : 'neutral'])}>
              <Icon name={folder ? 'folder' : 'file'} size={15} /></span>
            <span className="grid min-w-0 gap-0.5">
              <strong className="truncate text-[13px] font-medium">{name}</strong>
              <span className="truncate text-xs text-muted-foreground">{item.connectionName}</span>
            </span>
          </a>
          <span className="absolute top-2 right-2">
            <FavoriteButton name={name} favorited disabled={change.isPending}
              onClick={() => change.mutate({ connectionId: item.connectionId, scope: item.scope, path: item.path, favorite: false })} />
          </span>
        </li>
      })}</ul>}
  </Card>
}
