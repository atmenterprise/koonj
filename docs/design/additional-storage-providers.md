# Plan: Installable storage connectors (Azure Blob, ADLS Gen2, GCS, SFTP, NFS, HDFS, SharePoint/OneDrive)

Status: Draft
Related branch: `30-include-additional-support-for-data-sources-hdfs-databricksdeltalake-sharepoint-etc`

## Goals

1. **No preloaded connectors.** A fresh Koonj install ships with only the local filesystem connector. Every other connector is installed when someone needs it.
2. **Installed from the UI.** Admins install, upgrade and remove connectors in the console. Each project turns on only the connectors it uses.
3. **Reusable outside Koonj.** Connectors live in their own `storage-connectors` repository, with an API that has no Koonj, Spring or JPA dependencies. Other projects can use them as ordinary Maven dependencies.

## Is it possible?

Yes. One limit shapes the design: connector code runs inside the JVM, so it is loaded once per Koonj instance, not once per project. That gives two levels:

| Level | Who | What it does |
|---|---|---|
| **Install** (instance-wide) | `KOONJ_ADMIN` | Downloads, verifies and loads a signed connector bundle on every node. |
| **Enable** (per project) | Project admins with the new `CONNECTOR_ENABLE` permission | Makes an installed connector available in that project's storage connection form. |

You can let project admins install from the trusted catalog themselves. That's an install followed by an enable, and to them it looks like installing per project. Uploading a bundle from outside the catalog stays with instance admins.

Java 21 has no Security Manager, so a loaded connector has full access to the JVM. Installing one is a trust decision, which is why bundles must be signed and installs are restricted to admins (see Security).

## What the code allows today

1. **Connectors are compiled in.** `StorageConnectorFactory` collects Spring beans and expects exactly one bean for each value of the `ProviderType` enum. The `LOCAL`, `SMB`, `NAS`, `AWS_S3`, `MINIO`, `RUSTFS`, `SCALITY` and `CUSTOM_S3` values are fixed at build time, and the UI repeats them in `api/types.ts`.
2. **The connector interface depends on Koonj internals.** `StorageConnector` takes the JPA entity `StorageConnection` and the AWS `AwsCredentials` type, so it can't be reused elsewhere.
3. **There are only two storage kinds.** `StorageConnector.objectStorage()` is either true or false. Archive only works from mounted storage to object storage, and recall only works the other way (`FileTransferService.endpoints()`). After archiving, the original file becomes a symlink pointing at `koonj-ref://<id>` (`LocalStorageConnector.ARCHIVE_REFERENCE`). SFTP, HDFS and SharePoint are remote filesystems that fit neither kind.
4. **Credentials only work for AWS.** `StorageCredentialInput` takes just `accessKeyId`/`secretAccessKey`, `CredentialSnapshot` holds an `AwsCredentials`, `SecretReference` accepts only `aws-sm:`, and `StorageAuthentication.configure` contains S3-specific rules.
5. **The connection entity has S3-shaped fields:** bucket, endpoint, region, prefix and path-style.
6. **Existing databases will reject new values.** Hibernate creates a `CHECK` constraint on enum columns, and `ddl-auto=update` never changes it. `InterruptedJobRecovery` already drops legacy constraints the same way, so follow that pattern.
7. **Connector settings are global.** The S3 multipart and connection limits come from `application.yml`.

## Target architecture

```
storage-connectors (separate repository, own release cycle)
├── storage-connector-api      SPI: pure Java 21, no Spring/JPA/Koonj. Semver.
├── storage-connector-testkit  Conformance tests (TCK) every connector must pass
├── storage-connector-bundle   Maven plugin/assembly that builds a signed bundle
├── connectors/
│   ├── local                  Local / NAS / NFS paths (also used by core, see below)
│   ├── smb
│   ├── s3                     Presets: AWS, MinIO, RustFS, Scality, custom
│   ├── azure-blob             Blob and ADLS Gen2
│   ├── gcs
│   ├── sftp
│   ├── hdfs
│   ├── sharepoint             SharePoint and OneDrive for Business
│   └── opendal                Optional, later: long-tail services through Apache OpenDAL (see assessment)
├── catalog/                   Release key and docs for the signed catalog index
└── ui/                        Public catalog page (React + Vite Maven module), deployed to GitHub Pages

koonj (this repository)
└── koonj-server
    ├── connectorruntime       Registry, class loaders, bundle store, verification
    └── depends on storage-connector-api (+ storage-connector-local, built in)
```

### Reuse in other projects

- `storage-connector-api` and every connector are published as ordinary Maven artifacts, for example to GitHub Packages or Maven Central. Another application adds `storage-connector-api` plus `storage-connector-azure-blob` and discovers connectors with `java.util.ServiceLoader`.
- The API has no Koonj concepts: no projects, roles, jobs, catalog or encryption. Koonj adds those around it.
- The testkit is published too, so other teams can check their own connectors against the same contract.

### Connector API (SPI)

The interfaces below are a sketch; the exact names will be settled in the PR.

```java
// Discovered with ServiceLoader (META-INF/services/...ConnectorProvider)
public interface ConnectorProvider {
    ConnectorDescriptor descriptor();
    Connector open(ConnectionConfig config, CredentialMaterial credentials, ConnectorContext context);
}

record ConnectorDescriptor(
    String id,                    // "azure-blob"
    String version,               // "1.2.0"
    String apiVersion,            // SPI version it was built against, e.g. "1.0"
    String displayName, String icon,       // icon = lucide-react name, keeps the UI consistent
    List<Preset> presets,         // e.g. s3: aws, minio, rustfs, scality, custom
    ConnectorCapabilities capabilities,
    JsonSchema options,           // non-secret settings (host, container, siteId, ...)
    List<CredentialKind> credentialKinds,  // each with its own JSON Schema; fields marked secret
    List<String> identityModes)   // e.g. "aws-default-chain", "azure-default-credential"

enum StorageKind { MOUNTED, OBJECT, REMOTE_FS }
enum StubStrategy { SYMLINK, STUB_FILE, NONE }
enum StorageTier { HOT, COOL, COLD, ARCHIVE }

record ConnectorCapabilities(StorageKind kind, boolean archiveSource, boolean archiveTarget,
    StubStrategy stub, boolean coldTiers, boolean capacity, boolean resumableWrites)

public interface Connector extends AutoCloseable {
    void checkConnectivity() throws IOException;
    void testAccess() throws IOException;
    Optional<StorageCapacity> capacity() throws IOException;
    void visitFiles(String subPath, Consumer<ScannedFileInfo> visitor) throws IOException;
    Optional<ScannedFileInfo> stat(String path) throws IOException;
    FileAttributes attributes(String path) throws IOException;
    InputStream openRead(String path, long size) throws IOException;
    void write(String path, InputStream data, long length, StorageTier tier) throws IOException;
    void delete(String path) throws IOException;
    // Stub handling, driven by capabilities().stub()
    void writeStub(String path, String reference, Commit commit) throws IOException;
    Optional<String> readStub(String path) throws IOException;
    void restore(String path, InputStream data, long length, Commit commit) throws IOException;
    Optional<Instant> requestColdRestore(String path) throws IOException;
}
```

- `ConnectionConfig` is a plain record: connection ID, base path or bucket, endpoint and a validated options map. The core maps its `StorageConnection` entity onto it.
- `CredentialMaterial` contains already-decrypted values. **Connectors never see wrapping keys, KMS or Secrets Manager.** The core resolves secrets and passes in only what the connector needs.
- `ConnectorContext` provides a logger, a metrics hook, the connector's own settings (see below) and a host allowlist check. Connectors should not read environment variables directly.
- The API's own semver controls compatibility. The core refuses to load a bundle built against an API major version it doesn't support.

### What stays in the core

- `local` (LOCAL, NAS and NFS paths) is built in. It has no third-party dependencies, archive needs a mounted source, and FUSE and Samba rely on it. It's the same artifact as `connectors/local`, added as a dependency, not a fork. A newer `local` bundle from the catalog or an upload upgrades it; the built-in version remains the fallback.
- The core keeps encryption, `aws-sm:` secret references, the AWS external ID logic for assume-role, project scoping, permissions, transfer orchestration, checksums, reservations, locks and recovery. Connectors only move bytes and list files.

## Connector runtime in Koonj

### Class loading

- Each installed connector version gets its own child-first `URLClassLoader`. Its parent exposes only the JDK and the `storage-connector-api` packages.
- This keeps the AWS, Azure, Google, Hadoop, Netty and Jackson versions inside one connector from clashing with the core or with each other. The core keeps its own AWS SDK for Secrets Manager and KMS. The S3 connector bundles its own copy.
- `ConnectorRegistry` replaces `StorageConnectorFactory`. It maps `(connectorId, version)` to a loaded provider and caches open `Connector` instances per storage connection, closing them when the connection changes or the connector is removed.

### Bundles

- A bundle is a ZIP containing `connector.json` (the descriptor, plus its SHA-256), `lib/*.jar` and a detached signature.
- The bundle file is stored in PostgreSQL (`bytea`), which is the single source of truth. Each node caches it in `KOONJ_CONNECTOR_CACHE_DIR`. That avoids needing a shared volume in Compose or a ReadWriteMany volume in Kubernetes. The largest bundle, HDFS, is about 40 MB, which is acceptable.
- Nodes load bundles lazily. When `koonj-server` or `koonj-transfer-worker` meets a connection whose connector isn't loaded yet, it fetches the bundle from the database, checks the hash and signature, and loads it before running the job. So embedded mode and RabbitMQ mode both work, and no broadcast is required. An optional RabbitMQ fanout event (`koonj.connector.changed`) can warm the cache and evict old versions sooner.

### Install, upgrade and remove

| Action | Behaviour |
|---|---|
| Install | Download from the catalog, or upload a file (admins only). Check the signature and the API version, load it, then mark it `INSTALLED`. Takes effect without a restart. |
| Upgrade | Load the new version alongside the old one. New jobs use the new version, and running jobs finish on the old one. Once those jobs finish, close the old instances and release the old class loader. |
| Remove | Refused while any storage connection references the connector. Otherwise disable, wait for jobs to finish, then unload. |
| Pin | Optionally, a project can stay on a specific installed version. |

Class loaders sometimes can't be fully released, for example because of leaked threads. After many upgrades an operator may need to restart the node, and the guide should say so.

### Data model (server)

- `ConnectorInstallation`: id, version, apiVersion, sha256, signer key ID, status, bundle bytes, installedBy, installedAt. **This table is instance-wide, not project-scoped.** Document it as a deliberate exception to project isolation. Only `KOONJ_ADMIN` can write to it.
- `ProjectConnector`: projectId, connectorId, enabled, pinnedVersion. Scoped by `ProjectScope` like everything else.
- `StorageConnection`:
  - Replace the `ProviderType` enum column with `connectorId` (string) plus `preset` (string, nullable).
  - Replace the S3 fields with an `options` JSON text column validated against the connector's schema. Keep the existing columns readable during migration.
  - `authMode` becomes a string. The core keeps its own modes (`HOST_IDENTITY`, `ENCRYPTED_CREDENTIALS`, `SECRET_REF`), and identity modes declared by a connector are stored as `connector:<mode>`.
- **Migration at startup**, following the `InterruptedJobRecovery` pattern:
  - Drop the enum check constraints.
  - Map `LOCAL`/`NAS` to `local`, `SMB` to `smb`, and `AWS_S3`, `MINIO`, `RUSTFS`, `SCALITY` and `CUSTOM_S3` to `s3` with the matching preset.
  - Copy bucket, endpoint, region, prefix and path-style into `options`.
- **Upgrading existing deployments:** if existing connections use `smb` or `s3`, those connectors are installed automatically from the bundled bootstrap set and turned on for those projects only. Fresh installs get only `local`.
- Credential envelopes: add a version. v1 envelopes are read as the `s3` connector's `access-keys` credential kind. `CredentialTarget` includes `connectorId`, `preset` and a hash of the options, so changing the host or site forces new credentials to be entered.

### API

| Endpoint | Permission | Purpose |
|---|---|---|
| `GET /api/v1/admin/connectors` | `CONNECTOR_INSTALL` | List installed connectors, plus the catalog with available versions |
| `POST /api/v1/admin/connectors` | `CONNECTOR_INSTALL` | Install from the catalog `{id, version}`, or upload a bundle as multipart |
| `POST /api/v1/admin/connectors/{id}/upgrade` | `CONNECTOR_INSTALL` | Upgrade to a newer version |
| `DELETE /api/v1/admin/connectors/{id}` | `CONNECTOR_INSTALL` | Remove (409 if still referenced) |
| `GET /api/v1/connectors` | `CATALOG_VIEW` | Connectors enabled in the current project, with descriptors and schemas |
| `GET /api/v1/connectors/catalog` | `CATALOG_VIEW` | Every bundle in the signed catalog, with its download URL and whether it is installed |
| `PUT /api/v1/connectors/{id}/enabled` | `CONNECTOR_ENABLE` | Enable or disable in the current project; optionally install from the catalog first |

- Add `CONNECTOR_INSTALL` and `CONNECTOR_ENABLE` to `PermissionRules` and `RolePermissions`, and show them in the UI's role settings. Defaults: install → `KOONJ_ADMIN`, enable → `KOONJ_ADMIN`.
- Storage connection endpoints accept `connectorId`, `preset`, `options` and a credential `{kind, fields}`. The core validates against the descriptor's JSON Schema before calling the connector.
- MCP: `McpTools` gets a read-only `list_connectors` tool and stops hard-coding the SMB/LOCAL mapping. Install, upgrade and remove are **not** offered over MCP or API keys. Check `deploy/scripts/mcp/mcp-bridge.mjs` too.

### UI

- **Admin → Connectors** (new page in `modules/admin`):
  - A catalog grid with name, version, signer, size and capabilities (archive source/target, cold tiers).
  - Install, upgrade and remove actions, with confirmation dialogs that warn that installing runs third-party code.
  - Build it from the shared `DataTable`, `Badge`, `Button`, `Dialog` and `ApiPageState` components.
- **Project settings → Connectors:** a list of installed connectors with enable toggles. If the user has the permission, also "install from catalog".
- **Connector catalog view:** administrators see every bundle the signed catalog lists, every version, with its size, SHA-256, signer and capabilities. Project members follow the link under **Projects → Storage connectors** to the public catalog site, <https://storage-connectors.appsthatmatter.uk>. **Download** links go straight to the bundle's release asset on GitHub (see [Distribution](#distribution-releases-and-the-public-catalog)); Koonj never proxies the file. Administrators also get **Install** on the same list.
- **Storage connection form** (`ConnectionSettings.tsx`):
  - The provider picker lists only the project's enabled connectors and their presets.
  - Option and credential fields are rendered from the descriptor's JSON Schema with the existing form primitives, so a new connector needs no new UI code.
  - Fields marked secret are write-only, as today.
- Replace the hard-coded lists in `api/types.ts` (`providerTypes`), `storageAuthentication.ts`, `ConnectionRow.tsx`, `StorageConnectivity.tsx` and the catalog and dashboard modules with descriptor data from a `useConnectors()` hook. Update `mappers.ts` and the contract tests.
- Icons come from the descriptor as lucide names and are rendered through `Icon`, so connectors can't introduce arbitrary images or styles.

### Settings

Each new setting goes into `application.yml`, `deploy/docker/.env.example`, `docker-compose.yml` (for both `koonj-server` and `koonj-transfer-worker`), `assembly.xml`, the CI `package-validation` checks and the deployment guide.

| Setting | Default | Purpose |
|---|---|---|
| `KOONJ_CONNECTOR_CATALOG_URL` | empty | Where to find available connectors, such as `https://atmenterprise.github.io/storage-connectors/catalog.json`; empty means offline (upload only) |
| `KOONJ_CONNECTOR_TRUSTED_KEYS` | Koonj release key | Public keys accepted for bundle signatures |
| `KOONJ_CONNECTOR_ALLOW_UNSIGNED` | `false` | Development only |
| `KOONJ_CONNECTOR_ALLOW_UPLOAD` | `true` | Let admins upload bundles from outside the catalog |
| `KOONJ_CONNECTOR_CACHE_DIR` | `/var/lib/koonj/connectors` | Bundle cache on each node |
| `KOONJ_CONNECTOR_<ID>_<SETTING>` | per connector | Connector-level tuning, passed through `ConnectorContext` (for example the current S3 multipart limits) |
| `KOONJ_STORAGE_HOST_ALLOWLIST` | empty (no restriction) | Limits the hosts connectors may reach (SSRF protection) |
| `KOONJ_AZURE_ALLOW_DEFAULT_CREDENTIAL`, `KOONJ_GCP_ALLOW_ADC` | `false` | Gate cloud workload identity, like `KOONJ_AWS_ALLOW_DEFAULT_CHAIN` |

### Security

- **Signed bundles only by default.** Verify the signature against `KOONJ_CONNECTOR_TRUSTED_KEYS` (Ed25519 or Sigstore/cosign) and check the SHA-256 again every time a node loads the bundle from the database.
- **Only admins can install.** Not available over MCP or API keys. Every install, upgrade, remove and enable is written to the audit log and sent as a notification through the outbox.
- **Connectors never see wrapping keys.** They get only decrypted, connection-specific credentials, and only for the duration of a call.
- **Network:** the core enforces endpoint validation (HTTPS, no user info) and the host allowlist before opening a connector.
- **Remaining risk:** in-process connectors can do anything the JVM can. If untrusted third-party connectors are needed later, add an out-of-process mode, such as a gRPC sidecar per connector using the same API, without changing the UI or the data model.

### Packaging and CI

- **Koonj images and the ZIP** contain only the core and the `local` connector, plus a small bootstrap set (`smb`, `s3`) used only to migrate existing deployments.
- **The `storage-connectors` repository** has its own CI:
  - Unit tests and the TCK for each connector.
  - Integration tests against disposable services: LocalStack/MinIO, Azurite, `fake-gcs-server`, `atmoz/sftp`, a single-node `apache/hadoop`, an NFS server, and WireMock for Graph.
- **Releases:** see [Distribution](#distribution-releases-and-the-public-catalog).
- **Koonj CI** pins a `storage-connector-api` version and runs a compatibility job that loads the latest bundles of every connector into the runtime.

### Distribution: releases and the public catalog

End users, including people who don't run Koonj, must be able to find and download verified bundles one at a time.

**Where the files live**

| What | Where | Why |
|---|---|---|
| Bundles (`<id>-<version>.connector.zip`) | Assets of a GitHub Release, tag `v<version>` | Public repositories serve release assets without signing in, so browsers, `curl` and Koonj can all download them. Release assets can't be replaced silently: a version is published once |
| `catalog.json`, `catalog.json.sig`, `release-keys.pub` | GitHub Pages, next to the catalog page | A stable HTTPS URL for `KOONJ_CONNECTOR_CATALOG_URL`; each release also attaches a copy |
| Maven artifacts (API, testkit, bundle tooling, connectors with their `connector` zip classifier) | GitHub Packages (Maven) | For developers building connectors or hosts. GitHub Packages requires a token even to read public Maven packages, so it is not the end-user download location |

**Release workflow** (`storage-connectors/.github/workflows/release.yml`, on a `v*` tag):

1. Set the version from the tag, build and test, and sign every bundle with `CONNECTOR_SIGNING_KEY` (an Actions secret).
2. Verify each bundle against `catalog/release-keys.pub`, which is committed and is also what hosts trust.
3. Create the GitHub Release `v<version>` with the bundles attached.
4. Build the catalog by **merging** the new bundles into the currently published catalog. The previous catalog's signature is verified first. A version that is already listed with a different SHA-256 fails the release, because published versions are immutable.
5. Sign the catalog, deploy it to GitHub Pages with the catalog page, and publish the Maven artifacts to GitHub Packages.

Bundle URLs in the catalog are absolute release-asset URLs, built from a template (`https://github.com/<owner>/<repo>/releases/download/v{version}/{file}`). Connectors released together share a version. The catalog format already allows independent versions per connector, and the merge keeps older versions listed.

**Catalog page** (`storage-connectors/ui`, served by GitHub Pages):

- A Maven module (`storage-connector-ui`) holding a React + Vite app. It uses the Koonj console's stack and design system: TypeScript, Tailwind CSS 4 with the same design tokens, `class-variance-authority` primitives (`Button`, `Badge`, `Card`), `lucide-react` icons, TanStack Query and the Geist font. Maven runs `npm ci`, the Vitest suite and `vite build` into `ui/target/dist`; `-Dui.skip` skips it.
- Reads `catalog.json` from the same origin. It is built with relative asset paths, so it works under the Pages `/<repository>/` path.
- Lists each connector with all its versions: display name, presets, capabilities, API version, size, SHA-256 and signer.
- **Download** goes straight to the GitHub release asset. The page shows how to check the SHA-256 and how to install the bundle in Koonj.
- Shows the catalog URL and the release public key so administrators can configure `KOONJ_CONNECTOR_CATALOG_URL` and `KOONJ_CONNECTOR_TRUSTED_KEYS`.

**In Koonj:**

- The server reads the same signed catalog. `GET /api/v1/connectors/catalog` returns every entry, each with its absolute HTTPS download URL resolved against the catalog URL, so the browser downloads directly from GitHub.
- The UI shows the catalog to every project user, with **Download** links, and to administrators with **Install** as well.
- Koonj never relays bundle bytes to browsers. Server-side installs still download, check the catalog's SHA-256 and check the bundle signature as before.
- GitHub redirects release downloads to `*.githubusercontent.com`. The server follows at most five redirects itself, and each hop must be HTTPS without user info and inside `KOONJ_STORAGE_HOST_ALLOWLIST`.

## Provider matrix

| Connector (preset) | Kind | Archive role | Options | Credential kinds / identity | Library |
|---|---|---|---|---|---|
| **local** (local, nas, nfs) — built in | MOUNTED | source, recall target (symlink stubs) | absolute path; the `nfs` preset optionally checks the fstype in `/proc/mounts` | host identity | none |
| **azure-blob** (blob) | OBJECT | target, recall source | account URL `https://<acct>.blob.core.windows.net`, container | shared key, SAS, client secret / Azure default credential | `azure-storage-blob`, `azure-identity` |
| **azure-blob** (adls-gen2) | OBJECT | target, recall source | account URL `https://<acct>.dfs.core.windows.net`, filesystem | same as blob | `azure-storage-file-datalake` |
| **gcs** | OBJECT | target, recall source | bucket, projectId | service-account JSON / ADC | `google-cloud-storage` |
| **sftp** | REMOTE_FS | source and recall target (SFTP symlinks), or target | host, port, root path, `hostKeyFingerprint` (required) | password, private key (+passphrase) | `sshj` |
| **hdfs** | REMOTE_FS | source (`STUB_FILE`; HDFS symlinks are off by default) and target | `hdfs://nn:8020` or HA nameservice, root path, principal, `krb5.conf` | simple (host identity), Kerberos keytab | `hadoop-client-api` + `hadoop-client-runtime` (shaded) |
| **sharepoint** (sharepoint, onedrive) | REMOTE_FS | catalog and archive source (`STUB_FILE` or copy only), recall target | site URL, siteId, driveId, library path | M365 client secret or certificate (app-only, `Sites.Selected`) | `azure-identity` + Graph REST |

The existing `smb` and `s3` connectors move to the new repository unchanged in behaviour.

## Phases

### Phase 0: Connector API and runtime (no new providers)

1. **Create the `storage-connectors` repository** with `storage-connector-api`, `-testkit` and the bundle tooling. Define the API above, including capabilities, stub strategies, storage tiers and credential kinds.
2. **Move `local`, `smb` and `s3`** into it as API connectors. Map the S3 storage classes to `StorageTier` there.
3. **Add the `connectorruntime` package to Koonj:** class loaders, the bundle store, signature checks, `ConnectorRegistry`, lazy loading on the transfer worker, and an adapter from `StorageConnection` to `ConnectionConfig`.
4. **Generalize the transfer code.** `FileTransferService.endpoints()`, `CatalogScanService`, `TransferReservations` and `ConnectionService` should rely on capabilities, not `objectStorage()`.
5. **Credentials and data model:** generalize credentials (envelope v2, `CredentialMaterial`), and run the migration (constraints, `connectorId`/`preset`/`options`, bootstrap installs).
6. **Connector API endpoints, permissions and the UI pages** (Admin → Connectors, Project → Connectors, schema-driven connection form).

**Exit criteria:**
- Existing deployments upgrade with their connections intact. `smb` and `s3` are installed automatically only where they're used.
- Archive and recall behave exactly as before in both embedded and RabbitMQ modes.
- A fresh install shows only `local`.
- Installing `s3` from the UI works without a restart.

### Phase 1: NFS preset, GCS, Azure Blob and ADLS Gen2

- **NFS:** a preset of the built-in `local` connector, so it works with FUSE and Samba.
- **azure-blob:**
  - Use a blob client for the blob preset and a DFS client for ADLS Gen2, which gives real directories and atomic rename.
  - Upload with parallel block uploads, tuned through `KOONJ_CONNECTOR_AZURE_BLOB_*`.
  - Map `requestColdRestore` to Archive-tier rehydration, which takes up to 15 hours.
- **gcs:** resumable uploads with CRC32C checks. The Archive class can be read immediately, so `requestColdRestore` returns empty.
- **Checksums:** Koonj's own checksum stays the source of truth. Also compare provider checksums where they exist.

### Phase 2: SFTP

- Pool SSH clients per connection, and never across projects.
- **Host key checking is mandatory.** The UI fetches the fingerprint and the admin confirms it. No silent trust-on-first-use.
- Write to `.<name>.koonj-part`, then rename. Resume by appending at an offset.

### Phase 3: HDFS

- Build a `Configuration` per connection and set `fs.hdfs.impl.disable.cache=true`.
- **Kerberos:**
  - Log in from the keytab per connection with `UserGroupInformation.loginUserFromKeytabAndReturnUGI`.
  - Wrap each call in `doAs`.
  - Keep the keytab in a temp file only the process can read, and delete it after login.
- Use `listStatusIterator` for scans, and `getFileChecksum` (COMPOSITE_CRC) where it's available.
- Because connectors are installed on demand, the ~40 MB Hadoop client only costs space where HDFS is installed.

### Phase 4: SharePoint and OneDrive

- **Scanning and transfer:**
  - Scan with delta queries (`/drives/{id}/root/delta`).
  - Upload through upload sessions: chunks in multiples of 320 KiB, files up to 250 GB.
  - Download through `@microsoft.graph.downloadUrl`.
- **Archive behaviour:** the default is copy-and-keep. Optionally, replace the file with a `.koonj` stub and record the item ID, eTag and quickXorHash so you can tell whether it changed.
- **Caveats to document:**
  - Retention labels and holds can block deletes.
  - Deleted items go to the recycle bin, so space isn't reclaimed right away.
  - Throttling (429 with `Retry-After`) needs backoff.
- Personal OneDrive is out of scope.

## Changes in every phase

- **Permissions:** keep using `STORAGE_MANAGE`, `TRANSFER_RUN` and the other existing rules for connections and jobs. Every connector lookup goes through `ProjectScope`, and a project can only use connectors that are enabled for it.
- **Docs:**
  - Add a "Connectors" section to `docs/guide/DEPLOYMENT-GUIDE.md` covering install, the offline catalog, signing keys, upgrades and restarts.
  - Give each connector its own guide in the `storage-connectors` repository, covering auth setup and least-privilege roles (Azure "Storage Blob Data Contributor", GCS `roles/storage.objectAdmin`, Graph `Sites.Selected`).
- **FUSE:** no changes. It serves only mounted sources from the built-in `local` connector.

## Suggested order and PRs

**storage-connectors repository**
1. `feat: connector API, testkit and bundle tooling`
2. `feat: local, smb and s3 connectors`
3. `feat: gcs connector`
4. `feat: azure blob and adls gen2 connector`
5. `feat: sftp connector`
6. `feat: hdfs connector`
7. `feat: sharepoint and onedrive connector`
8. Optional, later: `feat: opendal connector for long-tail services` (after a benchmark spike, see the Apache OpenDAL assessment)
9. `feat: release workflow, catalog merge and public catalog page`

**koonj repository**
1. `feat: connector runtime, registry and bundle store`
2. `feat: migrate storage connections to connector ids and options`
3. `feat: connector admin and project APIs with permissions`
4. `feat: connectors admin page and schema-driven connection form`
5. `feat: nfs preset for local connector`
6. `feat: connector catalog view with download links`

## Assessment: Apache OpenDAL

[Apache OpenDAL](https://opendal.apache.org) is a Rust data access layer with one API for 50+ storage services. Its Java binding (`org.apache.opendal:opendal`) calls the Rust core through JNI, offers a blocking `Operator` and an `AsyncOperator`, and has retry and concurrency-limit layers. It was assessed as a replacement for, or addition to, Koonj's storage code.

**Verdict:** it would not make the current code meaningfully faster or more efficient. It is worth considering later as one optional connector for less common services.

### Why it wouldn't speed up the current code

1. **The S3 path is already tuned.** `S3CompatibleStorageConnector` uses the AWS SDK v2 async client on Netty with `S3TransferManager`. Multipart starts at 16 MB with 8 MB parts, and connection limits were tuned in #56. On the same network, OpenDAL's S3 service would see the same network and S3 limits; it doesn't remove them.
2. **Most of the cost is outside the storage library.** Transfers hash every byte with SHA-256 in Java (`FileTransferService`), then wait on network and disk. OpenDAL changes neither of those.
3. **The bridge between Java and Rust adds copying.** Data streamed through the binding is copied across the JNI boundary in buffers. For bulk transfers that's more work, not less.
4. **Local and SMB wouldn't gain anything.** OpenDAL's `fs` service is a wrapper over the same filesystem calls. Symlink stubs use Java's file APIs, and OpenDAL has no SMB service.

### Gaps against what Koonj needs

| Koonj need | OpenDAL |
|---|---|
| SMB, NFS | No SMB service. NFS works only as a mounted path through `fs`, which Koonj already has. |
| SharePoint | Not supported. OneDrive is listed. |
| Symlink stubs after archive | Not in the documented Java API. |
| S3 Glacier restore | Listed in the Rust core. Not confirmed in Java. |
| Azure Archive rehydration | Not listed for `azblob`. |
| Azure managed or workload identity | Only key, SAS and service principal are documented. |
| Credentials that rotate (`RefreshingSecretCredentials`) | Settings are fixed when an operator is created. Rotation means rebuilding it. |
| Storage class on each write | S3 has a `default_storage_class` setting for the connection. Choosing it per write from Java isn't confirmed. |
| OTLP metrics and logging | Only the retry and concurrency-limit layers are confirmed in Java. |
| API stability | The Java binding is versioned 0.5x, separately from the Rust core. Still pre-1.0. |

### Packaging risks

- **Alpine image:** Koonj images use `eclipse-temurin:21-jre-alpine`, so they need the `linux-x86_64-musl` and `linux-aarch_64-musl` builds. OpenDAL publishes those, but each image must include the right build per architecture. The all-platform build is about 200 MB.
- **Conflict with the connector runtime:** a JNI native library can only be loaded by one class loader per JVM. Running two versions of an OpenDAL-based connector side by side, as the upgrade design does, would fail with "native library already loaded in another classloader". Either load OpenDAL from a shared parent class loader or require a node restart when the OpenDAL connector is upgraded.

### Where it would help

OpenDAL's value is its breadth. In the plugin model, one `opendal` connector bundle could offer FTP, WebDAV, Dropbox, Google Drive, Backblaze B2, Alibaba OSS, Tencent COS, Huawei OBS and lakeFS as presets. Writing and maintaining a separate SDK connector for each of those isn't worth it.

### Recommendation

- **Keep the current code as it is:** local, NAS and NFS on Java file APIs; SMB; and S3 on the AWS SDK.
- **Write native connectors for the planned providers:** Azure Blob and ADLS Gen2, GCS, SFTP, HDFS and SharePoint. They need cold-tier rehydration, workload identity, credential rotation and stubs, which OpenDAL doesn't cover or doesn't confirm in Java.
- **Consider an `opendal` connector later** for the less common providers, once its Java binding reaches 1.0. Load it from a shared class loader to avoid the native-library problem.
- **Benchmark before deciding:** a one-day spike archiving the same 1 GB and 10 GB files to MinIO through the current connector and through OpenDAL's S3 service on the Alpine image. Compare throughput, CPU and memory.

Sources: the OpenDAL home page, Java binding docs and README, the services index, and the `s3` and `azblob` service pages, read in December 2026. The Java pages for GCS, ADLS, SFTP and HDFS weren't read, so details for those services are unverified.

## Open decisions

1. **Repository layout:** start with a separate `storage-connectors` repository now (recommended), or with a separate Maven reactor inside this repository that you split out later?
2. **Who installs:** instance admins only, or also project admins installing from the trusted catalog?
3. **Upload of unsigned or third-party bundles:** allowed for admins, or catalog only?
4. **Bundle storage:** PostgreSQL `bytea` (recommended, no shared volume), or object storage?
5. **Archive from SharePoint:** copy-and-keep only, or also stub-and-delete?
6. **Secret references:** add `azure-kv:` and `gcp-sm:` alongside `aws-sm:` now, or later?
7. **Apache OpenDAL:** run the benchmark spike now, or wait until its Java binding reaches 1.0?
