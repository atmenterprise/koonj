# Working on Koonj

Koonj is a project-scoped data catalog and storage archival platform. It scans local and SMB/NAS mounts and S3-compatible storage, catalogs files and their lineage, and runs archive and recall jobs. PostgreSQL stores catalog and job state, RabbitMQ dispatches transfer and notification work, and Keycloak provides authentication using OIDC/Basic Auth. FUSE can recall archived files on demand, with optional Samba access. FUSE is a work-in-progress codebase, so give it low priority.

## Where to work

The root `pom.xml` is a Maven reactor (Java 21, Spring Boot 3.5) with the modules `koonj-ui`, `koonj-notification-model`, `koonj-server`, `koonj-notification-worker`, `koonj-fuse`, and `koonj-assembly`.

| Path | Responsibility |
| --- | --- |
| `koonj-server/` | Spring Boot API, catalog scans, storage connectors and credentials, transfer admission and workers, and project-scoped MCP tools. Runtime defaults live in `src/main/resources/application.yml`. |
| `koonj-ui/` | React 19, TypeScript, Vite, Tailwind 4, and TanStack Query web console. Maven builds it through `npm`, but day-to-day work uses npm directly. |
| `koonj-notification-model/` | Shared JPA entities and repositories for notifications: outbox, deliveries, channels, rules, user preferences, and project invitations. |
| `koonj-notification-worker/` | RabbitMQ consumer that relays the outbox, routes, retries, and delivers notifications and invitation emails. The server owns writes to the notification outbox. |
| `koonj-fuse/` | Linux FUSE gateway for on-demand recall. Samba configuration and mount scripts live under `deploy/`. Low priority. |
| `deploy/` | Compose files (`deploy/docker/`), Dockerfiles, Nginx template, Keycloak realm and theme, LocalStack S3, Samba, OpenObserve dashboards, and scripts (`scripts/fuse/`, `scripts/mcp/mcp-bridge.mjs`). |
| `koonj-assembly/` | Builds the deployment ZIP from `assembly/assembly.xml`, which copies files from `deploy/`, `docs/guide/`, the module JARs, and the UI `dist/`. |
| `docs/guide/` | `DEPLOYMENT-GUIDE.md` and `FUSE-GUIDE.md`. These are shipped in the deployment ZIP. |

### Server packages (`uk.appsthatmatter.koonj.server`)

| Package | Contents |
| --- | --- |
| `controller`, `dto` | REST API under `/api/v1` and its request and response records. `GlobalExceptionHandler` maps errors to `ErrorResponse`. |
| `service` | Catalog scans, lineage, metadata, favorites, temperature policy, jobs, and transfers. Transfers are split across `FileTransferService`, `TransferDispatch`, `TransferRabbit`, `TransferRabbitWorker`, `TransferReservations`, `TransferTransactionLocks`, and `InterruptedJobRecovery`. |
| `connector` | `StorageConnector` implementations for local, SMB, and S3-compatible storage, created by `StorageConnectorFactory`. |
| `storageauth` | Storage credential handling: database-encrypted credentials, AWS Secrets Manager, KMS wrapping keys, workload identity, and refreshing S3 credentials. |
| `security` | Spring Security config, Keycloak role mapping, API keys, CSRF, `ProjectScope`, `PermissionRules`, and configurable `RolePermissions`. |
| `mcp` | MCP endpoint at `/api/v1/mcp`, its sessions and tools (`McpTools`), and account tokens. |
| `notification` | Outbox writer, notification admin and preference APIs, and the quota and license limit monitor. |
| `observability` | HTTP request logging and OTLP log export. |
| `entity`, `repository` | JPA entities and Spring Data repositories. The schema is managed by Hibernate (`KOONJ_DDL_AUTO`, default `update`). There are no Flyway or Liquibase migrations, so entity changes alter the live schema. |

### UI layout (`koonj-ui/src`)

| Path | Contents |
| --- | --- |
| `app/` | Console shell, routing (`Console.tsx`), `ProjectWorkspace`, providers, `Topbar`, and global `styles.css` design tokens. |
| `modules/` | Live feature pages: `home`, `catalog`, `activity`, `storage`, `management`, `admin`, `integration`, and `settings`. |
| `api/` | Axios `client.ts`, backend DTO `types.ts`, `mappers.ts`, per-domain `services/`, React Query `hooks/` (`queries.ts`, `mutations.ts`), and contract tests (`api.test.ts`, `*.test.ts`). |
| `auth/` | Keycloak adapter, `AuthGate`, account menu, and role and permission views. |
| `shared/` | Reusable UI (`shared/ui/primitives.tsx`, `feedback.tsx`, `ApiPageState.tsx`), notifications, and formatters. |
| `legacy/` | Earlier demo workspace. Live code does not import it, but `tsc` still type-checks it. Do not add features here or import from it. |

The Vite dev server proxies `/api/v1` and `/v3/api-docs` to the server at `127.0.0.1:8080`.

## Working across modules

- **Project isolation.** Every request is scoped to the project in the `X-Koonj-Project` header, which `ProjectScope` resolves. Worker threads use `ProjectScope`'s worker binding. Without a header the scope falls back to the `LEGACY` project ID. When changing catalog queries, storage lookups, transfers, notifications, or MCP tools, make sure repository queries filter by the current project and never trust a client-supplied ID without a scope check.
- **Authorization.** Server roles are `KOONJ_ADMIN`, `KOONJ_OPERATOR`, and `KOONJ_VIEWER` (`KoonjRoles`). Endpoints use `@PreAuthorize` with the expressions in `PermissionRules`, such as `CATALOG_VIEW`, `TRANSFER_RUN`, `TRANSFER_PURGE`, and `STORAGE_MANAGE`. These are evaluated by `RolePermissions`, which admins can configure per role. Add new permissions there instead of hard-coding role checks, and expose them in the UI role and permission settings when relevant. MCP tools and API key auth must apply the same permission checks as the REST endpoints.
- **API contracts.** When changing an endpoint, update the controller and DTOs alongside `koonj-ui/src/api/types.ts`, `mappers.ts`, the matching service and hooks, and the contract tests. Check `McpTools` and `deploy/scripts/mcp/mcp-bridge.mjs` if they use the changed operation.
- **Archive and recall.** Review persisted `TransferJob` and `JobEvent` state, `TransferReservation` path reservations, checksums, transaction locks, retry and resume behavior, and `InterruptedJobRecovery`. Transfers either run embedded or go through RabbitMQ (`koonj.transfer.rabbit.*`). In Compose, `koonj-server` relays jobs and the separate `koonj-transfer-worker` service, which uses the same image, executes them. Keep both modes working. Use disposable storage and services for integration checks.
- **Notifications.** The server writes to the outbox (`NotificationOutboxWriter`), and the worker delivers. Shared types belong in `koonj-notification-model`. Changing them affects both the server and the worker.
- **Runtime settings and packaged files.** When adding or changing a setting, update `application.yml` (env-var placeholder with a safe default), `deploy/docker/.env.example`, `deploy/docker/docker-compose.yml` (including the `koonj-transfer-worker` service if it applies), the overlays `docker-compose.otel.yml` and `docker-compose.openobserve.yml` when relevant, and `koonj-assembly/assembly/assembly.xml`. When adding a packaged file, also add it to the file checks in the CI `package-validation` job. Update the relevant guide in `docs/guide/`. Keep real credentials out of tracked files.
- **UI design consistency.** When adding or changing UI features in `koonj-ui`, keep the site's design consistent. Reuse the theme tokens in `app/styles.css` (CSS variables such as `--accent`, `--ink`, `--muted`, and `--border`, exposed to Tailwind as `bg-surface`, `text-muted-foreground`, `border-border`, and so on), the shared components (`Button`, `Badge`, `Icon`, `Metric`, `Progress`, `Dialog`, `ApiPageState`, and `LoadingRows`), and the Radix-based components in `src/components/ui/` (`DropdownMenu`, `Popover`, `Select`, `Tooltip`, and the TanStack Table `DataTable`) instead of introducing new colors, fonts, or one-off widgets. Icons come from `lucide-react` through `Icon`. Follow the layout and patterns of the existing pages in `src/modules/`. Fetch data through `src/api` hooks, not direct Axios calls in components.

## Setup and verification

Use JDK 21, Maven 3.9+, Node.js 22.12+ with npm, and Docker with Compose v2 for local services. Follow the [local development setup](docs/guide/DEPLOYMENT-GUIDE.md#option-c-local-development-stack) for PostgreSQL, LocalStack, Keycloak, and the server. From `koonj-ui/`, run `npm ci` and `npm run dev` to start the console.

Run the checks relevant to the change:

| Scope | Command and working directory |
| --- | --- |
| Server and notification worker tests | `mvn -pl koonj-server,koonj-notification-worker -am test` from the repository root |
| UI tests and type-checked build | `npm ci`, `npm test` (Vitest), and `npm run build` (`tsc --noEmit` and `vite build`) from `koonj-ui/` |
| Deployment ZIP | `mvn -pl koonj-assembly -am clean package` from the repository root. The ZIP is written to `koonj-assembly/target/`. |
| Compose config | `docker compose --env-file .env.example -f docker-compose.yml config -q` from `deploy/docker/` (add `--profile smb` for FUSE/Samba) |

The normal server tests use H2. The transfer integration test (`TransferRabbitIntegrationTest`) requires disposable PostgreSQL and RabbitMQ. The notification worker broker test runs when `KOONJ_TEST_RABBITMQ=true` and a configured broker is available. CI (`.github/workflows/ci.yml`) runs the server, worker, and UI checks, builds the ZIP, verifies its contents, validates the Compose files, and builds all four Docker images. Releases (`cd.yml`) run on unprefixed `X.Y.Z` tags.

See the [UI guide](koonj-ui/README.md) for browser setup and an archive/recall smoke test, the [FUSE guide](docs/guide/FUSE-GUIDE.md) for mount validation, and the [contribution guide](CONTRIBUTING.md) for coding conventions, branch naming (`feat/`, `fix/`, `docs/`), and Conventional Commit PR titles.
