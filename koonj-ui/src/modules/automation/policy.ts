import type { PolicyDefinition, PolicyEvent, PolicyPreviewDTO, PolicyRunState } from '../../api/types'
import { bytes, count, date, time } from '../../shared/ui/primitives'
import { accessWarning, categories } from '../insights/insightsView'

export const runTone: Record<PolicyRunState, string> = {
  SCANNING: 'blue', WAITING: 'yellow', RUNNING: 'blue', COMPLETED: 'green', PARTIAL_FAILURE: 'yellow',
  FAILED: 'red', STOPPED: 'neutral', NO_MATCHES: 'neutral', SKIPPED: 'yellow',
}
export const eventLabels: Record<PolicyEvent, string> = {
  STARTED: 'A run starts',
  SUCCEEDED: 'A run succeeds',
  FAILED: 'A run fails, has file errors, or is stopped or skipped',
  NO_MATCHES: 'Nothing matches',
}
export const files = (value: number) => `${count(value)} ${value === 1 ? 'file' : 'files'}`
export const isPurge = (policy: PolicyDefinition) => policy.operation === 'ARCHIVE' && policy.archiveMode === 'PURGE'
export const actionLabel = (policy: PolicyDefinition) => policy.operation === 'RECALL' ? 'Recall' : isPurge(policy) ? 'Archive and purge' : 'Archive copy'

const days = (value: number) => `${count(value)} ${value === 1 ? 'day' : 'days'}`

/** The rule in words, such as "Unused for 90 days · Video · over 100 MB · in shoots". */
export function describeRule(policy: PolicyDefinition) {
  const { minAgeDays, maxAgeDays, minBytes, maxBytes, folder } = policy
  return [
    policy.operation === 'ARCHIVE' ? minAgeDays !== null && `${policy.basis === 'MODIFIED' ? 'Not modified' : 'Unused'} for ${days(minAgeDays)}`
      : minAgeDays !== null && maxAgeDays !== null ? `Archived ${count(minAgeDays)} to ${days(maxAgeDays)} ago`
      : minAgeDays !== null ? `Archived at least ${days(minAgeDays)} ago` : maxAgeDays !== null ? `Archived in the last ${days(maxAgeDays)}` : 'Every archived file',
    policy.categories.map(category => categories[category].label).join(', '),
    minBytes !== null && maxBytes !== null ? `${bytes(minBytes)} to ${bytes(maxBytes)}` : minBytes !== null ? `${bytes(minBytes)} or more`
      : maxBytes !== null && `up to ${bytes(maxBytes)}`,
    folder && `in ${folder}`,
  ].filter(Boolean).join(' · ')
}

/** What someone should know before trusting a preview. */
export function previewNotes(policy: PolicyDefinition, { matching, mostPerRun, blocked, lastScannedAt, accessTimes }: PolicyPreviewDTO) {
  const limited = mostPerRun.fileCount < matching.fileCount || mostPerRun.sizeBytes < matching.sizeBytes
  return [
    limited && `One run takes at most ${files(mostPerRun.fileCount)} and ${bytes(mostPerRun.sizeBytes)}. Later runs continue with the rest.`,
    blocked.fileCount > 0 && `${files(blocked.fileCount)} (${bytes(blocked.sizeBytes)}) left out: the destination holds the same path for another source.`,
    accessTimes && accessWarning(accessTimes),
    `Based on the ${lastScannedAt ? `scan of ${date(lastScannedAt)}, ${time(lastScannedAt)}` : 'catalog. This storage has no completed scan yet'}.`
      + (policy.scanFirst ? ' Each run scans the source first, so it can match more files than shown here.' : ''),
    isPurge(policy) && 'Purge replaces the originals with links once the copies are verified. Archived files can be recalled.',
    policy.operation === 'RECALL' && 'Archive copies are kept.',
  ].filter((note): note is string => !!note)
}
