import { compressionExtensions, compressionLabels } from '../../api/mappers'
import type { ArchiveMode, Compression } from '../../api/types'

/** The archive mode and storage class fields of an archive form. The storage class is read from the form by name. */
export function ArchiveOptions({ mode, canPurge, onModeChange, storageClass = 'STANDARD', onStorageClassChange }: {
  mode: ArchiveMode; canPurge: boolean; onModeChange: (mode: ArchiveMode) => void
  storageClass?: string; onStorageClassChange?: (storageClass: string) => void
}) {
  const classes = ['STANDARD', 'STANDARD_IA', 'INTELLIGENT_TIERING', 'GLACIER_IR']
  return <>
    <fieldset className="archive-modes"><legend>Archive mode</legend>
      <label className="archive-mode"><input type="radio" name="archiveMode" value="COPY"
        checked={mode === 'COPY'} onChange={() => onModeChange('COPY')} />
        <span><strong>Copy</strong><small>Keep original files on the source server and store a copy in S3.</small></span>
      </label>
      <label className="archive-mode"><input type="radio" name="archiveMode" value="PURGE" disabled={!canPurge}
        checked={mode === 'PURGE'} onChange={() => onModeChange('PURGE')} />
        <span><strong>Purge</strong><small>Move files to S3, free up source disk space, and leave lightweight symlinks behind.</small>
          {!canPurge && <small>Requires an administrator.</small>}</span>
      </label>
    </fieldset>
    <label>Storage class<select name="storageClass" defaultValue={storageClass}
      onChange={event => onStorageClassChange?.(event.target.value)}>
      {(classes.includes(storageClass) ? classes : [storageClass, ...classes]).map(value =>
        <option key={value}>{value}</option>)}
    </select></label>
  </>
}

/** Optional packing of each selected file or folder into one compressed file. */
export function CompressionOptions({ value, onChange, mode, paths, barelyCompressible }: {
  value?: Compression; onChange: (value?: Compression) => void; mode: ArchiveMode; paths: string[]; barelyCompressible: boolean
}) {
  const wholeStorage = paths.includes('')
  const example = paths[0]?.replace(/\/+$/, '')
  return <div className="grid gap-2">
    <label>Compression<select value={value ?? ''} disabled={wholeStorage}
      onChange={event => onChange(event.target.value ? event.target.value as Compression : undefined)}>
      <option value="">None</option>
      {(Object.keys(compressionLabels) as Compression[]).map(format => <option key={format} value={format}>{compressionLabels[format]}</option>)}
    </select><small>{wholeStorage ? 'Select files or folders to compress. The storage root cannot be compressed.'
      : 'Packs each selected file or folder into one compressed file.'}</small></label>
    {value && !wholeStorage && example && <div className="transfer-selection"><div className="transfer-selection-note grid gap-1.5" aria-live="polite">
      <p><strong>{example}</strong> is archived as <strong>{example + compressionExtensions[value]}</strong>{paths.length > 1 && <>, and the other selections likewise</>}.</p>
      {mode === 'PURGE' && <p>The originals are removed once the archive is verified, and a link to the compressed file takes their place.
        Applications that open the original paths will no longer find them.</p>}
      <p>Files inside cannot be recalled one at a time or found by catalog search.</p>
      {barelyCompressible && <p>Most of this selection is already in a compressed format, so it will save little space.</p>}
    </div></div>}
  </div>
}
