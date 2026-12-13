# Cold/hot heatmap and stale data discovery

Tracks [issue #2](https://github.com/atmenterprise/koonj/issues/2).

**Goal:** show files by last access time, size and type, so that cleanup candidates such as "1.8 TB of .mov/.raw/.zip files
untouched for more than 180 days" are obvious and can be archived from the same page.

## Status

| Phase | Work | Status |
| --- | --- | --- |
| **1. Demo-ready view** | `extension` column, `GET /api/v1/insights/summary`, `/heatmap` and `/files`, the Insights page and the Home card, using the modified date. | In review: [koonj #72](https://github.com/atmenterprise/koonj/pull/72) |
| **2. Real access time** | Optional `lastAccessedAt` in connector API 1.2, stored by scans. Age becomes last activity in Insights, Catalog and MCP. | In review: [storage-connectors #1](https://github.com/atmenterprise/storage-connectors/pull/1), then [koonj #73](https://github.com/atmenterprise/koonj/pull/73) |
| **3. Act on it** | Archive a whole group by filter, resolved on the server. | Built on `feat/archive-from-insights`, not yet in review |
| **4. Later** | Folder drill-down, trends over time, CSV export, an MCP `find_stale_data` tool and alerts. | Built on `feat/archive-from-insights`, not yet in review |

Phase 2 also needs a connector release before existing SMB installs report access times.

## Page

```
Insights              [All sources] [Age by last activity] [Untouched for 180 days]
Stale data 1.8 TB | Share of source data 34% | Already archived 220 GB | Potential saving

QUICK WINS
 Video        .mov .mxf .mp4   1.1 TB    2,140 files   [Review] [Archive]
 Images       .raw .psd        420 GB    8,900 files   [Review] [Archive]

DATA AGE      Rows: [Type | Size | Location]   Values: [Total size | File count]
            <15d   15-30d   30-90d   90-180d   180d-1y   >1y
            HOT    WARM     COLD ------------------------------
 Video       .       .        -         -         +        #

FILES         Video, over 1y                                        [Archive]
```

Figures are examples.

## Rules

- **Last activity** is the later of accessed and modified. Without an access time it is the modified date, and the page says
  "not modified for" instead of "untouched for".
- **Candidates** are regular files on active sources with no archive copy. Files already copied are listed separately.
- **Quick wins** group stale files by category, show the top three extensions and rank by bytes. Categories don't overlap.
- **Stale is separate from COLD.** COLD follows the project's temperature policy. The stale period is chosen on the page
  (90 days, 180 days or 1 year, default 180).
- **Cleanup means archive only.** Archived files can be recalled. Nothing is deleted from Insights.

## Phase 3: archive a group

- `GET /api/v1/insights/archive-preview` takes the `/files` filters and returns, per source, the matching files and what one
  job would take. With a destination it also counts files whose archive path belongs to another source.
- `POST /api/v1/insights/archive` queues one job for one source. It needs `CATALOG_VIEW` and `TRANSFER_RUN`, plus
  `TRANSFER_PURGE` for Purge. The client sends the filter, never a list of files.
- A job takes at most 1,000 files, largest first. Files whose last transfer failed come last, so they can't block the rest.
- `minAgeDays` is required and at least 1, so recent files can't be archived in bulk.
- The catalog may be older than the storage. The job therefore keeps the age limit, and the worker checks each file again
  before archiving it. A file used since the last scan is skipped and its catalog entry is refreshed.
- Copy stays the default. The dialog says that only Purge frees space.

## Phase 4: folders, trend, export, MCP and alerts

- **Folders:** `folder` is an optional filter on every Insights endpoint and on the archive request, so all views agree.
  `GET /api/v1/insights/folders` ranks the next level down, or the sources when no connection is given.
- **Trend:** `stale_snapshots` holds one row per source, UTC day, stale period (90, 180, 365) and basis. A scheduled task
  replaces the day's rows on each run. `GET /api/v1/insights/trend` adds them up. There is no history before the upgrade,
  and no trend for a folder or file type.
- **Export:** `GET /api/v1/insights/files/export` streams the filtered list as CSV, 1,000 files at a time.
- **MCP:** `find_stale_data` needs `CATALOG_VIEW` and only reads. Archiving still goes through `queue_archive`.
- **Alerts:** the `STALE_DATA` event is raised per project, for 180 days of inactivity. Rules set the size (1 TB by default)
  and the cooldown (one week by default). On startup the server drops the old `event_type` checks on PostgreSQL, as
  Hibernate does not extend them.

## Risks

- **Misleading access times:** `noatime` mounts freeze them, while backups and virus scans refresh them. Insights warns per
  source and can age files by modified date instead.
- **Koonj's own reads:** archiving reads the file. Koonj remembers the access time its read left and ignores it.
- **Losing archive state:** a change of access time alone must never clear checksums or archive links.
- **HDFS** files are cataloged as archived, so they don't appear in Insights.
- **Very large catalogs:** totals took about 1.4 s for 1M files on PostgreSQL. Add precomputed totals if that is too slow.
