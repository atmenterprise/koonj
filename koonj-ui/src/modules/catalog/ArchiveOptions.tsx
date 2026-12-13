import type { ArchiveMode } from '../../api/types'

/** The archive mode and storage class fields of an archive form. The storage class is read from the form by name. */
export function ArchiveOptions({ mode, canPurge, onModeChange }: {
  mode: ArchiveMode; canPurge: boolean; onModeChange: (mode: ArchiveMode) => void
}) {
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
    <label>Storage class<select name="storageClass" defaultValue="STANDARD">
      {['STANDARD', 'STANDARD_IA', 'INTELLIGENT_TIERING', 'GLACIER_IR'].map(value =>
        <option key={value}>{value}</option>)}
    </select></label>
  </>
}
