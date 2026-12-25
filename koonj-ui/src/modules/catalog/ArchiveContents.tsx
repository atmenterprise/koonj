import { useState } from 'react'
import { useFileContents } from '../../api/hooks/queries'
import type { FileMetadataDTO } from '../../api/types'
import { LoadingRows } from '../../shared/ui/feedback'
import { Button, bytes, count } from '../../shared/ui/primitives'

/** Lists the files inside a compressed archive, as recorded when it was made. */
export function ArchiveContents({ file }: { file: FileMetadataDTO }) {
  const [page, setPage] = useState(0)
  const contents = useFileContents(file.id, page)
  const { content = [], totalPages = 0, totalElements = 0, size = 0 } = contents.data ?? {}
  return <section className="inspector-provenance" aria-label="Contents" aria-busy={contents.isPlaceholderData}>
    <h4>Contents</h4>
    {contents.isPending ? <LoadingRows label="Loading archive contents" />
      : contents.isError ? <div className="row-actions"><p>Archive contents could not be loaded.</p>
        <Button icon="retry" onClick={() => void contents.refetch()}>Retry</Button></div>
      : !content.length ? <p>No contents were recorded.</p>
      : <div className="transfer-selection">
        <ul className="transfer-selection-list">{content.map(entry => <li key={entry.path} title={'SHA-256 ' + entry.checksumSha256}>
          <span>{entry.path}</span><small>{bytes(entry.sizeBytes)}</small></li>)}</ul>
        {totalPages > 1 && <div className="transfer-selection-pages">
          <span aria-live="polite">{count(page * size + 1)}–{count(page * size + content.length)} of {count(totalElements)}</span>
          <Button disabled={!page} onClick={() => setPage(page - 1)}>Previous</Button>
          <Button disabled={page + 1 >= totalPages} onClick={() => setPage(page + 1)}>Next</Button>
        </div>}
      </div>}
  </section>
}
