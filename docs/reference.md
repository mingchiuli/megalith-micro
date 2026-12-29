# Megalith Micro technical reference

[System overview](../README.md) · [Data and services](#data-and-service-dependencies) ·
[Modules](#applications-and-modules) · [Frontend](#frontend) ·
[Upgrades and rebuilds](#collaboration-compatibility-and-search-rebuilds) · [Build](#build)

## Service contracts

### Data and service dependencies

| Resource | Owners / clients | Responsibility |
| --- | --- | --- |
| MariaDB | `micro-base` | User and blog domain data, working drafts, immutable revisions, and transactional outbox rows |
| Redis | Auth, blog, exhibit, search, and sync services | Tokens and caches, blog runtime state, period visitor counts, distributed task locks, and collaboration Streams/state |
| RabbitMQ | Auth, user/blog outbox publishers and event consumers | Confirmed domain-event delivery and cache-invalidation broadcasts |
| Meilisearch | `micro-search-rs` | Public, admin and revision search projections |
| OpenObserve | Java, Rust and Bun OTLP exporters | Logs, traces and metrics |

`micro-exhibit-rs` reads article and author details together from `micro-base-java` and recommendations
from `micro-search-rs`. It also calls Base to increment article views. Base
uses `micro-search-rs` for search/list projections and batched read-count updates. Search maintenance
reads authoritative snapshots from `micro-base`. Auth cache misses fetch user access and role
authorization snapshots from `micro-base`; collaboration tickets use fresh authorization reads.
Role status, authority codes, and data permissions come from those role authorization snapshots.

### Route service directory

Manage shared route targets under **服务管理** (`/sys/services`). Each `m_authority.service_id`
refers to one `m_service` row without a database foreign key. Select the service in the authority
editor; its host and port are no longer copied into each route. Only register trusted Docker
aliases under `svc.chiu.wiki`, never the gateway itself. Changing a target moves **all** linked
routes. A referenced service cannot be deleted, even when its routes are disabled.

On a route-cache miss, Base reads enabled authorities and their services in one SQL statement
within one repeatable-read snapshot. `/inner/authority/list` still returns resolved
`serviceHost` and `servicePort`. Auth caches that result in Moka and Redis; service writes
enqueue route invalidation in the same transaction. HTTP and WebSocket requests still need
only one gateway authorization call. Before upgrading, follow the
[database and cache cutover](migration/cutover.md#maintenance-window).

Auth reads the shared route snapshot at startup and waits `megalith.auth.route-warmup-interval`
between reads (override with `MEGALITH_AUTH_ROUTE_WARMUP_INTERVAL`). Hits do not refresh the TTL.
After expiry or eviction a request can still arrive before the next warmup. Ticket issuance
continues to require fresh reads.

### Cross-border request budgets

Target one synchronous cross-border read per user action and normally at most two.
Count application SQL statements and Meilisearch HTTP calls, including session restoration,
authorization, retries and blocking refreshes; parallel requests still count. Track writes,
transaction control and background work separately. Asynchronous work can take more calls,
but must not block interactions or hold resources needed by foreground requests indefinitely.
These are operation budgets, not measurements of physical network round trips.

Explicit SQL/JPQL joins are prohibited, including in `JdbcClient` projections and migration
scripts. Use bounded subqueries or independent `UNION ALL` branches in a single statement;
assemble related rows in persistence convertors. Run `./gradlew :micro-base-java:checkNoSqlJoins`
and verify the query budget and ordering against MariaDB.

| Frontend operation | Normal remote reads | Why |
| --- | --- | --- |
| Ordinary authorization | 0 warm, up to 3 cold | One statement each for routes, user access and all role grants. Each cache still has its own eviction contract. |
| Login | 1 | One live snapshot for credentials, active roles, profile, assigned menus and grants. Auth queues the last-login write locally. |
| Public landing, list or detail session restoration | 0 | Forward cookies on the page request; no menu or profile lookup until private navigation. |
| Public keyword submission | 0–1 | Reuse the exact full first page from the suggestion request for five seconds, including a pending request. Other terms and pages query independently. |
| Navigation / profile | 0 warm or 1 cold / 1 | Auth selects the principal's roles from the shared navigation directory. Profile data stays fresh. |
| Create and open a new draft | 1 including ticket authorization | One live grant snapshot. Base builds the empty editor from the committed identity without reading it back. The identity and outbox writes are separate from this read budget. |
| Open existing editor / renew collaboration ticket | 2 / 2 including ticket authorization | One live grant snapshot plus one editor or renewal projection. Renewals omit bodies and spans; a missing room adds one full editor read. |
| Save, publish, change visibility | 1 per command before writing | Publishing reuses an unchanged version saved by this editor. Otherwise save and publish are separate commits. A failed publish must leave the saved version available. |
| Version preview or comparison / read token / asset ownership | 1 each | Load only the requested revisions, or just ownership and link. |
| Version list | 1 plain / 2 with keywords | A single MariaDB statement returns ownership, totals and summaries. Keyword search uses the live identity plus one article- and generation-filtered Meilisearch query. |
| Public recommendations | 0 on a hit | A miss fetches batches of 256 cards. Missing epochs also require an index task check and possibly a wait. |
| Admin article list | 1 on count hit | `compact=true` returns short previews. Count-only updates preserve unaffected cached counts. A full hit skips the public writer lock. On a miss Search rechecks under the lock and batch-fetches missing counts once. Base falls back to one scoped SQL query for unresolved IDs, not for zero. |
| Admin body hover | 0–1 | Complete short bodies and already opened previews need no query. Otherwise read the selected draft or publication at the listed admin revision. |
| Restore a version | 1 before writing | Reuse the preview or include the authorized version in the publish response. A legacy response can require a separate GET after success, never another publish. |
| Article export | 2 per page | Request matching IDs only, then read authorized articles, versions and spans together, preserving search order. |
| User management / authority management | 1 each | Include enabled role choices or the service directory in the first statement. User pagination and authority refreshes request only their rows. |
| Register and log in | 2 | One account and default-role snapshot, then one independent login snapshot. |
| Edit user, authority or menu and refresh | 2 | One preparation read and one list read. Menu writes load only tree edges/types and eviction keys, not all menu and role fields. |
| Role pages, role permissions, menu selections and directory exports | 1 per endpoint | Page parents before expanding memberships. |

`ReadBudget.oneSelect` checks MariaDB session counters in integration tests, including reads
made through `JdbcClient` that Hibernate's statement inspector cannot see. When profiling a
real page, also check repeated navigation, token renewal, SSR hydration and the write path.
Base records `megalith.sql.read.duration` with a fixed `projection` tag for selected single-statement
reads (including login, live grants, editor, article detail, admin preview, versions and pre-write
snapshots). The count and duration cover calls through the reader, including JDBC result conversion
and any connection acquisition inside that call, not just server execution time. They are not an
all-SQL counter. Compare with Hikari pool metrics and `megalith.meili.request.duration` separately.
SQL text, IDs, search terms and bodies are not metric labels.

These budgets assume a restored dashboard session. A private full-page reload still loads the
profile and navigation separately. Five existing endpoints accept `bootstrap=true`:

| Primary request | Additional routes checked by Auth | Combined `data` |
| --- | --- | --- |
| `GET /sys/user/page/{currentPage}` | `/sys/role/valid/all` | `{users, roles}`; options contain only code and name |
| `GET /sys/authority/list` | `/sys/service/list` | `{authorities, services}`; no menu assignments |
| `POST /sys/blog/draft/new` | `POST /sys/blog/edit/ticket` and `GET /sys/blog/edit/pull/echo` | `{editor, collaboration}`; otherwise `{id, collaborationEpoch}` |
| `POST /sys/blog/edit/ticket` | `/sys/blog/edit/pull/echo` | `{editor, collaboration}`; not used for renewals |
| `POST /sys/blog/{id}/publish?bootstrap=true&revisionId={revision}` | `/sys/blog/{id}/versions/{revision}` | The committed version, only for the matching revision in the POST body |

The gateway passes the opt-in flag and, for publication only, a typed revision ID alongside the ordinary route request. Auth checks
all routes and their service destinations in the same authorization snapshot. The trusted
principal's optional `includedRead` identifies the allowed GET. Base checks the exact grant and
flag, and still enforces article edit permission separately from collaboration. Without a matching
grant or during a rolling upgrade the original response shape remains valid: Vue requests the
missing resources normally, never treating an omitted grant as authorization. No new route rows are needed.
Deploy Base before enabling the combined path on Gateway and Auth, then deploy the frontend.
Roll back the frontend first. Use the same service host and port for each pair of routes.

For an interactive dashboard login, `POST /login` sets HttpOnly cookies and returns
`data: {user, menu}` only when both corresponding GET routes are allowed. Auth uses the
normal route directory and the account's live grants; no credentials, tokens or grants are
in the JSON response. Vue installs the menu before resolving the redirect without another
session request. Cookie-only responses, including during a rolling upgrade, and new page
loads of private pages without in-memory state still use `/token/userinfo` and `/auth/menu/nav`. A rejected
login is never refreshed or replayed. Later private navigations still refresh the menu.
Deploy Gateway before the frontend. The one-request budget covers browser session
initialization, not static assets, destination page data, database transaction
control or the asynchronous last-login commit. A cold gateway route cache can add a read.

Auth clears the local Redis failure counter and publishes `UserLoggedInMessage` to the
VPS RabbitMQ broker. No database mutation originates in Auth, so the authentication
notification is published directly, **not** through Base's MariaDB outbox. Base still
uses its transactional outbox for user and blog domain changes. The notification carries
only `eventId` (UUID), `userId`, `loginType` (`PASSWORD`, `EMAIL` or `SMS`) and
`occurredAt` (Unix epoch milliseconds). No credentials or profile data are included.

The publisher reuses its connection and confirm channels, sets persistent delivery and
`mandatory`, and waits up to five seconds including connection setup. A missing route,
negative confirmation or timeout returns HTTP 503 without session cookies. A timeout is
ambiguous: authentication may already have been recorded. Do not replay automatically.
For a one-time code, request a fresh code before retrying. Base updates `last_login` by
ID only when the event is newer, then acknowledges it. Duplicate, out-of-order and deleted
account deliveries are safe. Monitor `user.logged.in.queue.base`, its retry queues and DLQ.

When upgrading from synchronous login, first deploy the transitional Base from `0fdc3499`.
It supports both the old HTTP write and the RabbitMQ consumer. Verify every Auth replica
publishes login events before deploying a Base without the legacy route. To roll Auth back,
restore that transitional Base first and keep the consumer running until all publishers
have stopped and the main and retry queues have drained.

Base now requires Auth with `/inner/user/login/snapshot`, `/inner/user/authorization/{userId}`
and `/inner/menu/navigation` support. Keep these routes internal; never log credential projections.
To roll back to pre-snapshot Auth, first restore the transitional Base from `2ef76653`, which
supports both generations. Keep that Base until all Auth instances use the snapshot contracts.
Navigation v2 uses a shared empty-argument key; menu events also evict affected v1 keys for
rollback. Do not mix old and new Auth consumers during cutover: an old consumer cannot evict v2.

### Production networking and monitoring

The application host runs nginx, the frontend, the gateway, the business services, Redis and RabbitMQ.
The router hosts MariaDB, Meilisearch and OpenObserve. Each side resolves
its own private names; ordinary application DNS lookups do not travel across the tunnel.

| Namespace | Resolver | Records |
| --- | --- | --- |
| `svc.chiu.wiki` | Docker network aliases on the application host | `base`, `auth`, `exhibit`, `search`, `sync`, `gateway`, `frontend`, `redis`, `mq` |
| `infra.chiu.wiki` | Private dnsmasq on the application host | `db`, `search`, `observe` point to router nginx |
| `home.chiu.wiki` | LAN and home WireGuard dnsmasq instances | `monitor`, `clash` and `adguard` use the management proxy; `luci` uses uhttpd |

Compose service names remain valid for deployment and existing routes. Application URLs use
the aliases, so `search.svc.chiu.wiki` identifies the search application, whereas
`search.infra.chiu.wiki` identifies Meilisearch. The latter resolves on the host as well as
in containers. Keep actual addresses, peer keys and router configuration outside Git.

All application services export correlated OpenTelemetry traces, metrics, and logs. Browser traffic
is observed at the gateway; the browser does not export directly to the private APM endpoint.
Gateway request metrics use the authorized route pattern, with a bounded `unknown` label when the
auth response omits it.

**Public ingress.** VPS nginx terminates HTTPS, serves `/` and `/assets/` through the
frontend, and strips `/api/` and `/wsapi/` before forwarding to the gateway. It passes the
WebSocket upgrade headers on `/wsapi/`. SSR prefetch calls the gateway over the Docker network.

**Cross-border link.** The US application host reaches MariaDB, Meilisearch and OpenObserve
through the tunnel. Redis and RabbitMQ traffic stays on the VPS Docker network.
The dashed GFW (Great Firewall) line in the [diagram](architecture.svg)
marks a logical filtering boundary on the mainland side of the international Internet path,
not a measured network hop, a proxy we operate or the OpenWrt firewall. The two arrows show
who opens the WSS connection and who sends application requests, not two separate tunnels.
The paths taken by browsers, CI runners and operators depend on their locations.

WireGuard peers are symmetric. In the diagram, *client* means the peer
that initiates the connection and *server* means the listening endpoint.

| Path | Client → server | What travels inside |
| --- | --- | --- |
| Application | OpenWrt `chiu_wg` → VPS `wg0` via [wstunnel](https://github.com/erebe/wstunnel/blob/v10.7.1/README.md#wireguard) | VPS applications call router nginx. |
| Deployment | GitHub Actions runner → VPS `wg0` via native UDP | A separate, temporary peer runs the Compose deployment over SSH. |
| Administration | Operator device → OpenWrt over the home LAN or `wg_home` via native UDP | Private DNS, router administration and management UIs. |

**Private ingress.** The OpenWrt wstunnel client carries WireGuard UDP to the VPS wstunnel
server on TCP `8443`, independently of public nginx. On the router, nginx `stream` proxies
MariaDB. Its HTTP listeners proxy Meilisearch and OpenObserve ingestion.

**RabbitMQ.** Base, Auth, Exhibit and Search use `mq.svc.chiu.wiki:5672` on the VPS Docker
network. Publishing, confirms, deliveries and acknowledgements do not cross the tunnel.
The broker has no management plugin or HTTP listener. [Search maintenance](../scripts/README.md#search-maintenance)
uses `rabbitmqctl` on the VPS. Losing the site link interrupts MariaDB outbox access and
index writes, but not the local AMQP connections. See [VPS memory checks](../scripts/README.md#vps-memory-checks)
for the post-migration baseline and how to distinguish swap occupancy from memory pressure.

### Dynamic DNS and certificate renewal

**Finding the router.** OpenWrt DDNS checks the PPPoE WAN IPv4 address every five minutes.
It updates the public `home.chiu.wiki` A record through the NameSilo HTTPS API on change
and forces an update every 72 hours. The operator resolves this endpoint **before** connecting.

**Management access.** LAN dnsmasq answers the four management names locally before
AdGuard Home or OpenClash can process them. The independent `wg_home` resolver answers
the same names with the tunnel address. Neither resolver overrides the public DDNS endpoint.
On both addresses, uhttpd serves LuCI on `443` and nginx serves OpenObserve,
Zashboard and AdGuard Home on `9443`. Only the home LAN and the designated management peer
can reach these UIs, not the WAN or the application peer.
See the [router cutover checks](../scripts/README.md#router-cutover-checklist).

**macOS split DNS.** The `chiu-home` VPN service sends queries for the four management
names to the tunnel resolver only while connected. Other names, including the public
`home.chiu.wiki` endpoint, stay on the normal resolver. Disconnecting removes the VPN
rules so the home LAN can answer directly. This is a per-Mac setting, not part of the
exported WireGuard profile. See [setup, verification and rollback](../scripts/README.md#macos-split-dns).

**Zashboard.** The OpenClash button in LuCI opens `https://clash.home.chiu.wiki:9443/ui/zashboard/`.
The nginx container reaches the OpenWrt host through the mounted `clash.sock` Unix socket.
On the host, `socat` forwards requests to Mihomo over loopback TCP `9090`. This path carries
the dashboard, authenticated API calls and live WebSocket updates, not ordinary proxy traffic.
The operator peer cannot reach `9090` directly.

**AdGuard Home.** LuCI's Services menu shows the running version and links to
`https://adguard.home.chiu.wiki:9443/`, which requires a separate login. nginx uses
`adguard.sock` and a separate `socat` service to reach the web UI on loopback TCP `3000`.
LAN DNS is independent of this path: dnsmasq prefers AdGuard Home on `5335`, which forwards
allowed queries to OpenClash on `7874`. The management tunnel keeps its own resolver.

**Proving domain control.** Each host checks for renewal daily and requests a certificate
only when due. The ACME client writes temporary DNS-01 TXT records through NameSilo;
Let's Encrypt checks those records, not the DDNS A record. This does not require a public
HTTP listener on the router. Each host keeps its own private key.

| Host and certificate | Renewal check | Deployment and verification |
| --- | --- | --- |
| VPS: `chiu.wiki`, `*.chiu.wiki` | `megalith-acme-renew.timer` runs `acme.sh` at 03:00 UTC plus up to four hours of jitter. | The deploy hook validates the chain and key, switches the active certificate and reloads nginx. wstunnel checks for file changes every five minutes. A served-certificate mismatch on `443` or `8443` triggers rollback. |
| OpenWrt: `home.chiu.wiki`, `*.home.chiu.wiki` | Cron calls `/etc/init.d/acme renew` at 00:00 router time. | The ACME hotplug hook deploys to nginx, verifies all `9443` hostnames and rolls back on failure. The separate `acme.renew` event reloads uhttpd for LuCI. |

At 03:20 router time, a second job checks the management certificate, logs a warning if
fewer than 14 days remain and rechecks nginx deployment. This job does not test LuCI;
verify `luci.home.chiu.wiki` separately after renewal. A WAN address change does not
require certificate reissuance.

### Message and outbox topology

User and blog changes propagate through a transactional outbox and RabbitMQ. Each event has
dedicated consumers for authorization caches, search indexing, presentation state, or related
content cleanup.

The durable fanout exchanges and consumer queues are:

| Event | Exchange | Queues |
| --- | --- | --- |
| `AuthCacheEvictMessage` | `user.auth.menu.change.fanout.exchange` | `user.auth.menu.change.queue.auth` |
| `UserLoggedInMessage` | `user.logged.in.fanout.exchange` | `user.logged.in.queue.base` |
| `UserDeletedMessage` | `user.deleted.fanout.exchange` | `user.deleted.queue.blog` |
| `BlogChangedMessage` | `blog.change.fanout.exchange` | `blog.change.queue.es`, `blog.change.queue.cache`, `blog.change.queue.recycle` |
| `BlogAdminIndexMessage` | `blog.admin.change.fanout.exchange` | `blog.admin.change.queue.es` |

| Event | Producer module | Consumer module | Responsibility |
| --- | --- | --- | --- |
| `AuthCacheEvictMessage` | `micro-base-java` | `micro-auth-rs` | Invalidate authorization, menu, and route caches |
| `UserLoggedInMessage` | `micro-auth-rs` | `micro-base-java` | Advance the last successful login timestamp |
| `UserDeletedMessage` | `micro-base-java` | `micro-base-java` | Delete the user's blogs and emit the corresponding blog events |
| `BlogChangedMessage` | `micro-base-java` | `micro-search-rs` | Update the search index |
| `BlogAdminIndexMessage` | `micro-base-java` | `micro-search-rs` | Update admin blog and immutable revision projections |
| `BlogChangedMessage` | `micro-base-java` | `micro-exhibit-rs` | Evict published content and invalidate obsolete read tokens |
| `BlogChangedMessage` | `micro-base-java` | `micro-base-java` | Retain recycle-bin metadata for operator removals |

Domain writes and outbox entries commit in the same database transaction. The publisher removes
an outbox entry after RabbitMQ confirms publication and retries failed publications with bounded
backoff. Consumers use manual acknowledgements and confirmed retry publication; messages that
exhaust their delayed retries are retained in dead-letter queues for investigation and recovery.

A committed insert or administrative change signals the matching local publisher for the next
scheduler tick (default 200 ms). Rollbacks do not signal. Empty scans back off from 400 ms to
5 s; startup, pending work and lock misses do not wait for the idle interval. Notifications are
hints only: the shared lock and durable rows handle crashes and rolling replicas. A missed hint
can add a scan interval plus scheduling time. Compare `megalith.outbox.scans` and
`megalith.outbox.scans.empty` by producer, separately from pending-count gauge queries.

### Search and caching

Meilisearch serves public search and recommendations from `blog_search`. Administration
lists use `blog_admin_search`, and keyword version search uses `blog_revision_search`.
Base supplies the authorized owner, history generation and publication ID on the internal
revision request, never from browser parameters. Older clients without this scope still incur
an admin document lookup. Search records the count and latency of outbound requests in
`megalith.meili.request.duration` by operation and HTTP status, without query text or IDs.
Editing and version diff payloads are read from MariaDB so index lag cannot affect the editor. Content events carry
self-contained administration snapshots and monotonic projection revisions so consumers can reject
out-of-order updates without reading potentially stale index state. The search adapter initializes the three serving indexes at startup. Writers serialize revisions
per article across replicas and wait for the Meilisearch task before acknowledging the event.
The maintenance rebuild validates staging indexes and swaps all three pairs atomically.
The returned previous index UID holds the backup after the swap. Recommendation cursors use
short-lived sorted snapshots in Redis. Public keyword results use Meilisearch relevance with read count and update time as tie breakers.
Public search issues one Meilisearch query per page and accepts gzip responses. The index
searches the full text, but the response omits raw bodies. `allInfo=false` crops suggestions to 12 words;
`allInfo=true` keeps titles and descriptions and crops body matches to 50 words. Clients display
`highlight.content` and fetch full text through the detail endpoint.
Search owns the public index and its Redis epoch. Under the public lock it retires the epoch
**before** a document change, read-count update or index swap. A new epoch becomes visible only
after the task succeeds or outstanding tasks drain. Startup retires the old epoch too. All
writers must follow this protocol; stop old Search writers before switching and restart Search
after any out-of-band index restore. A count-only change copies the current ranking pointer
with its original expiry (default two minutes), not the list. A content change or expired
pointer restarts pagination rather than serving the retired list to an old cursor.
Never retry an ambiguous swap automatically.

Admin read counts are keyed by public epoch. After a count-only Meilisearch change succeeds,
Search atomically moves the old Redis hash, updates only changed IDs and publishes the new epoch
last. Neither a partial fill nor the move extends the original TTL. Content mutations and swaps
never carry the hash forward. A complete Redis hit is usable only if the same
epoch is still active after the batch read. Partial hits, retired epochs and missing epochs use
the locked path; missing epochs require a task drain before any new count cache can be filled.

A first-page hit in the last eighth of the ranking lifetime (15 s by default) can enqueue a
refresh without delaying the response. One bounded worker per Search process uses a shared
warmup lock, then checks the public epoch and active snapshot again under the publication lock.
Redis promotes the staged pointer atomically only after the original deadline. Count changes
carry both pointers forward without extending their lifetime. Content changes retire both.
No idle scans or maintenance warmups run. A failed refresh leaves the original expiry intact;
a cold miss still uses the ordinary locked build. Allow room in Redis for an additional list.

For `DRAFT_UPSERT` and `DRAFT_DELETE`, a published snapshot matching the current article,
history generation and publication ID need not rewrite version history. A new generation,
unseen publication or explicit revision still takes the history path. Old messages missing a
publication payload still read the previous publication fields from the admin document.

The admin index stores 121 Unicode characters per draft/publication preview (the last character
indicates overflow). Full bodies remain searchable. The browser opts in with `compact=true`;
Base returns at most 120 characters and a `bodyRef` for long or unpopulated previews. Hover on
such a row uses the same list grant and `previewId`, `adminRevision`, `draft` to read the body
from MariaDB. Ownership or `BLOG_VIEW_ALL` and the revision must still match. Old documents
show `…` until the next indexing event or a [maintenance rebuild](../scripts/README.md#search-maintenance);
full hover remains available. Upgrade Base and Search before the frontend requests compact
lists. Older clients still receive full bodies. No automatic rebuild or database migration runs.

The first recommendation page for an epoch reads the published cards and applies the
read-count and publication-age formula. `total` counts all article identities;
`publishedTotal` counts only identities with a published revision. Public and administration rebuilds
validate against those respective counts. Article visits update MariaDB counters;
concurrent increments for the same article on one Base replica queue behind an active write
and share the following delta. Acknowledgements wait for the corresponding commit. Never
retry an ambiguous increment. Redis `blog:changed-read-counts:v1` contains only changed IDs,
not uncommitted deltas. Each ordinary statistics tick (default 60 s) claims up to one batch
(default 500 IDs), then reads and sends cumulative values. Failures requeue IDs; crashes or
lost Redis hints are repaired by a full reconciliation on the first tick and hourly per
active scheduler, under the same distributed lock. Maintenance still suspends both paths.

Ordinary and read-token requests call `GET /inner/blog/{blogId}/detail` once. Base reads the
online revision, access mode, read count and author display fields in one MariaDB statement.
Exhibit sends `knownRevisionId` only while holding the immutable body and masking spans for that
article and revision. Base omits the body only on a match; a stale hint returns the new body in
the same response. A missing or offline article never falls back to cache. Permission checks and
masking remain per request. View increments are separate asynchronous writes. Exhibit must
support `/detail` before deploying a Base that no longer serves the two-step publication API.
The `blog.change.queue.cache` consumer evicts affected versions across exhibit replicas and
invalidates obsolete read tokens. The admin list displays cumulative reads, not weekly reads.
Published articles use the periodically synchronized public search count; missing counts are
filled in a single MariaDB query for IDs already on the authorized page. A zero is a valid count.

Site visitor counts are distinct from article reads. Auth records unique IPs in Redis HyperLogLogs;
exhibit reads the current UTC+08:00 day, ISO week, month and year using the same keys. Each bucket
gets a TTL on first write (2, 8, 32 and 367 days respectively); neither reads nor subsequent writes
extend it. No service has to be online at midnight. Deploy auth and exhibit together: the new buckets
start empty. If existing visitor totals must be retained, pause visit writes and verify each old
counter was reset for the current period before copying it into the corresponding period key and
setting its TTL. Do not import a counter whose period is unknown. After all old replicas are retired,
operators can `UNLINK` the legacy fixed keys
`{visit_record}_day`, `{visit_record}_week`, `{visit_record}_month`, `{visit_record}_year`,
`statisticsFinishKey`, `hot_read` and the five `blog:existence:v1:` keys (`bitmap`, `ready`,
`rebuild-lock`, `staging`, `rebuild-touched`). Keep `blog:event-revision:*` for token invalidation.

Auth and exhibit use [cache-rs](../libs/rust/cache-rs/) with Moka L1 and Redis L2. The
[Java cache starter](../libs/java/cache-java/README.md) uses Caffeine for L1. Both implementations
share the versioned key format and distributed eviction contract.

### Stateless collaboration

`micro-sync-rs` uses YRS CRDT for collaborative documents and Redis for coordination across
replicas. Document and awareness updates flow through shared Redis Streams to connected clients.
Snapshots, presence, connection leases, and compaction state also live in Redis, allowing any
replica to serve any room without sticky sessions or a dedicated room owner.

## Applications and Modules

### Deployable Applications

| Module | Compose service / CI input | Responsibility |
| --- | --- | --- |
| `micro-gateway-rs` | `micro-gateway-rs` | Streaming HTTP/WebSocket proxy, origin checks, centralized authorization entry point, and dynamic routing |
| `micro-auth-rs` | `micro-auth-rs` | JWT, login, route authorization, and authorization snapshot caches |
| `micro-base-java` | `micro-base` | Users, roles, menus, authorities, data permissions, blog content, versions, recycle bin, and both transactional outboxes |
| `micro-exhibit-rs` | `micro-exhibit-rs` | Content presentation, visit statistics, and presentation state |
| `micro-search-rs` | `micro-search-rs` | Meilisearch full-text search and index event consumption |
| `micro-sync-rs` | `micro-sync-rs` | Stateless real-time collaboration backed by YRS CRDT and Redis |
| `micro-frontend-ts` | `megalith-frontend` | Vue 3 SSR, server prefetch, client hydration, and embedded static assets |

The seven deployable applications live at the repository root. Shared libraries live in
`libs/java/` and `libs/rust/`. Gradle, Cargo, and Bun use their own root manifests and lockfiles where applicable.

### Shared Java Modules

| Module | Responsibility |
| --- | --- |
| `cache-java` | Caffeine L1 + Redis L2 caching, exact eviction, and replica-wide invalidation |
| `common-contract-java` | Result, error, paging, validation, security, and message contracts |
| `common-arch-java` | The shared ArchUnit rules every Java application runs in its layering test |
| `common-native-hints-java` | Shared third-party GraalVM compatibility hints, discovered through Spring AOT factories |

`micro-base-java` keeps its infrastructure for HTTP, RPC, observability, messaging, the outbox,
scheduling, and SQL export under `wiki.chiu.micro.common`. Spring Boot discovers the configurations
through the base application's `META-INF/spring/org.springframework.boot.autoconfigure.AutoConfiguration.imports`.
The outbox package has its own domain, application, adapters, and configuration.

`common-contract-java` groups its contracts directly under `wiki.chiu.micro.common`. It uses
`result` for response envelopes, `error` for error codes, `exception` for the runtime exception types that
carry them, `message` for event payloads, `model` for cross-service projections, `enums` for
shared domain enumerations, `constant` for shared constants, `page` for the paging envelope,
`security` for the trusted principal and internal headers, and `validation` for reusable request
validators. `common-arch-java` owns
`wiki.chiu.micro.common.arch` and holds the ArchUnit rules that give every application the same
layer rules instead of one hand-written rule set per service.

`common-native-hints-java` owns `wiki.chiu.micro.common.nativehints`. The cache starter and
`micro-base-java` bring it onto the runtime classpath for Netty's leak-detector method lookup.
Redisson brings in Netty in both modules; Base also resolves it through Lettuce and the RabbitMQ
client. The hints library does not pull Netty into applications that do not use it.
Caffeine and cache serialization hints stay in `cache-java`; HTTP payloads and service resources
stay in each service's registrar. The native-hints artifact is published alongside the cache starter
with the same `cache-v` release version.

### Java application boundaries

Both domains in the base application use the same ports-and-adapters layout:

| Package | Responsibility |
| --- | --- |
| `domain` | Business entities and domain state without delivery or infrastructure dependencies |
| `application.model` | Use-case-specific inputs, outputs, pages, and event context |
| `application.port.in` | Use cases exposed to HTTP, messaging, and schedulers |
| `application.port.out` | Persistence, remote service, Redis, search, and object-storage capabilities required by use cases |
| `application.service` | Use-case orchestration; depends on domain types and ports rather than adapters |
| `adapter.in.*` | Functional WebMVC handlers/routes, the Spring Security filter chain, RabbitMQ consumers, and schedulers |
| `adapter.out.*` | HTTP clients, Spring Data repositories and JPA entities, transactional writers, Redis, Meilisearch, metrics, object storage, and token codecs |
| `config` | Spring wiring, configuration properties, RabbitMQ topology, AOT hints, and application configuration |

Each domain in `micro-base-java` owns its internal HTTP interfaces and RPC records in
`adapter.in.http.contract`. The handlers implement those interfaces, and the functional routers
register the endpoints under `/inner`. Rust clients use the HTTP contracts in `libs/rust/api-rs`.

`domain` and `application` are framework-free: no Spring, Hibernate, Redisson, Jackson, micrometer,
or search engine type appears there, and neither layer names another service's wire contract.
Adapters may use those frameworks but never reach into `config` or across to the opposite adapter
direction, and `config` is the only place that knows every implementation: application services
carry no Spring annotations and are declared as beans there.

Messaging input adapters translate shared queue envelopes into application commands before invoking
use cases. Domain models do not construct or consume aggregate transport snapshots; conversion lives
in adapter convertors. Shared business enums, value objects, and application read projections remain
available through `common-contract-java`.

Input adapters call ports, and application services call output ports. Spring Data, Redisson,
remote HTTP contracts, and storage clients stay behind output adapters. Application services
prepare inputs and coordinate use cases; persistence adapters own the short transactions that
commit domain writes and outbox entries. An export or download use case returns the rows to export,
and the adapter that offers the download renders the script with `wiki.chiu.micro.common.export` and writes the
response. Both domains return the framework-free `common.application.model.Page`. The HTTP
`common.web.convertor.PageConvertor` renders it as the `common-contract-java` `PageAdapter`
without changing the listing's numbering: users and roles report zero-based indexes, articles
and versions report one-based numbers. `common-arch-java` runs
the shared dependency, transaction, and package-layout rules for every application, and a service
adds only the rules it needs on top. Transaction checks identify persistence writers by their
method/class annotations, follow persistence helpers and method references, and reject Spring Data
repository reads without relying on a `Wrapper` class-name suffix. Read-only transactions and reads
outside write transactions remain supported. Data conversion belongs in dedicated adapter
`*Convertor` classes.

The base application imports the typed auth client from its blog outbound adapter.
The outbox publisher and management
endpoint select USER or BLOG explicitly. The search source inspects only the BLOG backlog.

### Rust application boundaries

Rust module directories, Cargo packages, binaries and images use the `-rs` suffix.
Library targets use the Rust spelling `_rs`; workspace dependencies can use shorter import aliases.
Compose and CI use the Rust module names. `micro-auth-rs` and `micro-exhibit-rs` remain reachable
at `auth.svc.chiu.wiki:8081` and `exhibit.svc.chiu.wiki:8083`. Both use `libs/rust/cache-rs`, the
typed contracts in `libs/rust/api-rs`, service wiring in `libs/rust/service-runtime-rs`, and the
same confirmed RabbitMQ retry/dead-letter protocol as search through `libs/rust/messaging-rs`.
Auth explicitly registers the JSON password, email, and SMS
`POST /login` handler previously installed by Spring Security. See the
[base cutover instructions](migration/cutover.md) and the
[migration acceptance report](migration/acceptance.md).

`micro-search-rs` runs on Tokio and Axum at port 8085. It owns the search HTTP contract.
`micro-base-java` and `micro-exhibit-rs` keep their typed clients in their outbound HTTP adapters.
The `megalith-micro-search-rs` image serves `search.svc.chiu.wiki:8085`. The binary embeds
`micro-search-rs/application.yml`. The Rust services use the `megalith-otel-rs` workspace
crate in `libs/rust/otel-rs` for OTLP traces, metrics, logs and W3C propagation.
Compose may supply the existing dotted Spring configuration keys or their uppercase environment
forms, including the Redis password, RabbitMQ credentials and Meilisearch key. The rebuild reads
source snapshots and writes staging indexes through application ports. The outbound adapters own
base HTTP, Meilisearch, Redis locks and RabbitMQ queue checks. Public writes,
read-count batches and recommendation snapshots coordinate across replicas in Redis.


The collaboration service separates protocol, application, and infrastructure concerns. The
gateway organizes its code around authentication, forwarding policies, and HTTP/WebSocket delivery:

| Service area | Responsibility |
| --- | --- |
| `micro-sync-rs/domain` | Yjs protocol handling and collaboration event/state models |
| `micro-sync-rs/application` | Room, relay, lease, presence, and compaction orchestration through store ports |
| `micro-sync-rs/adapter/inbound` | Axum WebSocket and health delivery |
| `micro-sync-rs/adapter/outbound/redis` | Redis Streams, snapshots, presence, workers, connections, and external Lua scripts |
| `micro-gateway-rs/client` | Pooled downstream HTTP and the bounded auth control-plane client |
| `micro-gateway-rs/proxy` | Authorized-route models and no-I/O origin, header, URI, and WebSocket-frame policies |
| `micro-gateway-rs/handler`, `middleware` | Axum HTTP/WebSocket delivery and single-pass authorization flow |

`micro-sync-rs` application code depends on store traits and application-level errors; Redis
connections, keys, and Stream IDs are encapsulated by the outbound adapter. The gateway keeps
no-I/O forwarding policies separate from the clients, handlers, and middleware that perform
network operations.

Sync owns the relay, health probe, expired-lease cleanup and compaction workers in a single
Tokio task set. An unexpected worker exit fails the service. After the HTTP server stops,
Sync cancels those tasks and waits up to five seconds for them to exit. Only successful
compactions are acknowledged; pending tasks can be reclaimed by another worker.

## Frontend

`micro-frontend-ts` serves the public site and administration interface using Vue 3 and Bun. It is
built and deployed independently of the Java and Rust services. Dependency versions are declared
directly in `micro-frontend-ts/package.json` and resolved into the single root `bun.lock`.

Public and administration routes are rendered on the Bun server and hydrated by Vue in the
browser. Each SSR request creates isolated Vue Router, Pinia, i18n, head-management, and HTTP
state. The server prefetches route data through `micro-gateway-rs`, and the browser reuses it
during hydration. Browser API and WebSocket requests reach the gateway directly through nginx.

Authentication uses HttpOnly cookies. The SSR server forwards request cookies to the gateway and
propagates refreshed `Set-Cookie` headers. Access and refresh tokens stay outside browser
JavaScript and client-side storage.

### Editor collaboration and drafts

The administration editor combines Yjs real-time collaboration with local and server draft
persistence. Document changes synchronize with `micro-sync-rs` over WebSocket and merge through the
CRDT. IndexedDB buffers offline changes, while `m_blog_draft` stores the current server-side working
copy. Autosaves accept incomplete titles, descriptions, and content; explicit version saves and
publication require all three fields to be nonblank. Version saves create immutable rows in
`m_blog_revision`; publishing moves the blog's published revision pointer without modifying history.
The version page compares the selected version with its immediate predecessor. The application layer
prepares the current identity,
working draft, published revision, and next revision number before a short persistence transaction;
conditional revision checks reject competing saves without querying inside the write transaction.

SSR renders only the editor shell. For new drafts the opt-in creation request uses the same
fresh authorization and absolute deadline as the ticket endpoint. Auth sets `includedRead` only
if both extra grants match. After committing the new identity and outbox entry, Base initializes
the empty room and signs the lease. If initialization or signing fails, Base returns the committed
identity so the browser can open it via the ticket endpoint without creating another draft.

For existing articles, the browser opens the editor through the ticket
endpoint. Base reads one `REPEATABLE_READ` editor snapshot, ends the transaction, then initializes
the room with that same content and signs the lease. Neither ticket nor draft is serialized into
SSR HTML. A ticket failure falls back to the authorized editor GET for local recovery; retries
still use the ticket endpoint. Each new editor creates an independent server draft and records
its ID in the URL.
Rooms and local draft keys include an article's `collaborationEpoch`. Publishing (including restoring a
historical publication), deleting a working draft, or recovering a deleted article starts a new epoch;
ordinary draft saves and status changes keep it. The blog service initializes each room through the
sync service before signing a ticket. Redis atomically installs one YRS seed, including empty documents;
browsers never independently seed the same room. On `renew=true`, Base reads current ownership,
visibility, render mode and epoch before checking `HEAD /inner/rooms/{roomId}/initialize` on
Sync. Only an initialized room (204) skips loading the seed. A missing room or old Sync
(404/405) uses the fully authorized initialization path. Upgrade Base and Sync before the
frontend starts requesting renewals. Older callers keep the original paths.

Browser autosave waits for 5 seconds of inactivity or 20 seconds of continuous changes while
saving is enabled and online. Pending saves are serialized; manual saves still flush immediately.

Collaboration tickets use authoritative user/role reads at the existing single route-authorization
boundary. Their authorization expires within 60 seconds of that check, and the gateway terminates
connections at that absolute deadline, including downstream connection time. Replaying a ticket cannot
extend its lifetime. Clients renew and reconnect 15 seconds before expiry; denied authorization pauses
editing while retaining local content. Epoch changes preserve the old content as read-only recovery
copies and reload the current editor state. Old-epoch HTTP saves are rejected with 409.
The editor supports online collaboration when local storage is unavailable. Published blogs open a
newer active draft automatically; older drafts are retained as read-only history and never override
the published version. A newer active draft is based on the current published revision and has a
later saved timestamp.

### Runtime and configuration

Vite builds the client and SSR bundles, then Bun AOT packages the compiled server, runtime and assets into
`micro-frontend-ts/dist/bin/megalith-frontend`. The service exposes `/actuator/health`, performs
graceful shutdown, and exports correlated OpenTelemetry traces, metrics, and logs.

| Variable | Default / production value | Purpose |
| --- | --- | --- |
| `PORT` | `1919` | Bun SSR listen port |
| `SSR_API_BASE_URL` | `http://127.0.0.1:8088` / `http://gateway.svc.chiu.wiki:8088` | Gateway used for SSR prefetch |
| `APP_ORIGIN` | Incoming request origin | Origin forwarded for cookie-authenticated requests |
| `OTEL_SERVICE_VERSION` | Package version / deployed Git SHA | Frontend release identifier |
| `OTEL_EXPORTER_OTLP_ENDPOINT` | `http://127.0.0.1:5080/api/default` / `http://observe.infra.chiu.wiki:5080/api/default` | Base OTLP endpoint for traces, metrics, and logs |
| `LOG_LEVEL` | `info` | Console and OTLP application log threshold |

See the [SSR architecture](../micro-frontend-ts/docs/ssr-architecture.md) for request flow,
authentication, caching, observability, failure behavior, and deployment details.

## Core Design

- **Single-pass authorization:** the gateway calls `POST /inner/auth/route` once to resolve both
  the target service and trusted principal. Business services use the gateway-injected
  `X-Megalith-Principal` as their identity source.
- **Two-level caching:** `#[cache]` in Rust and `@Cache` in Java use explicit versioned namespaces
  and canonical argument hashes. Reads and exact eviction share distributed key locks;
  invalidations are broadcast to every replica.
- **Short write transactions:** services perform reads, validation, and input preparation outside
  a transaction. Persistence adapters commit writes and the matching outbox entries in a short
  transaction, with ArchUnit enforcing ownership boundaries.
- **Reliable domain events:** user and blog changes commit to a MariaDB transactional outbox before
  confirmed publication through RabbitMQ. Independent consumers handle cache eviction, search
  indexing, and related content cleanup.
- **Stateless collaboration:** `micro-sync-rs` uses YRS CRDT and shared Redis for session streams,
  snapshots, and presence, allowing connections to be distributed across replicas.
- **Native resource packaging:** runtime hints cover reflective Java APIs and serialization, and
  Redis Lua resources are bundled into Java and Rust executables.
- **Correlated observability:** Java, Rust, and Bun services propagate trace context and export
  OpenTelemetry traces, metrics, and logs to the monitoring infrastructure.

### Collaboration compatibility and search rebuilds

Deploy Base and Gateway before the frontend. Editor publication sends `draftRevision` and
`collaborationEpoch` together. Base validates both against the live write snapshot and rejects
stale versions with HTTP 409; a history restore or legacy request omits both. Gateway marks
pre-forwarding authentication failures with `WWW-Authenticate: Bearer error="invalid_token"`.
Keep that response header intact through nginx so session renewal works.

Changes to ticket payloads, authorization deadlines, room names, or draft-write contracts require
a coordinated maintenance window when old and new replicas are incompatible:

1. Ask active editors to retain/export uncommitted work. Stop new traffic and close old gateway
   WebSockets. Stop all blog writers, including user-deletion consumers, before replacing services.
2. Existing databases must contain a non-null `collaboration_epoch` UUID for every article; the
   application assigns epochs to new articles and does not backfill existing rows at startup.
   Preserve Redis and IndexedDB data: room names isolate collaboration epochs, local drafts remain
   available as recovery copies, and old Redis rooms expire under their retention policy.
3. Deploy auth, blog, sync, gateway, and frontend together. Set
   `MEGALITH_BLOG_SYNC_URL=http://sync.svc.chiu.wiki:8089` in the application host's Compose
   environment for `micro-base`. The sync initialization route
   `/inner/rooms/{roomId}/initialize` is internal-only and must never be added to external gateway routes.
   Keep service clocks synchronized, as with JWT validation.
4. Verify independent new drafts, cross-replica collaboration, historical restoration, 409 on old-epoch
   writes, automatic renewal, and forced closure of a raw client at ticket expiry before restoring traffic.

Before upgrading Base, run [expand-outbox-payload.sql](sql/base/expand-outbox-payload.sql)
on the application database during a maintenance window. Confirm `m_outbox_event.payload`
is `MEDIUMTEXT` or larger before resuming writes. An event may carry both draft and
publication text; the article column limit is not an event size limit. Do not shrink the
column on rollback. Avoid mixing old and new recycle consumers while deleting or recovering
articles: old consumers cannot preserve the new recovery metadata.

Before upgrading an existing database to version-history indexing, ensure MariaDB has
`m_blog.history_generation` as `BIGINT NOT NULL DEFAULT 0`. Existing rows and newly created
articles start at generation zero. Each recovery uses the new revision's database-generated ID
as its history generation. Rebuild the three indexes before serving version lists, then resume
the search consumers before blog writes. The rebuild checks the revision index against the
source's `revisionTotal` in addition to the public and admin counts.

For a search rebuild, set `megalith.blog.maintenance.read-only=true` on **every** blog replica and wait
for old writable replicas and in-flight writes to finish. Drain the BLOG outbox (including paused rows)
and both search queues, retries, and dead-letter queues; then stop all search consumers using search
maintenance mode. Confirm source status and queue checks pass before calling the rebuild endpoint.
Creation, draft/version saves, publication, draft deletion, status changes, deletion, and recovery all
reject writes in maintenance mode. Visit counting remains available, and the existing statistics lock
excludes concurrent read-count synchronization. If a swap response is lost, inspect the Meilisearch task before retrying. A successful swap leaves the previous data under the staging UIDs. Restore consumers and writable replicas only after
validating all three indexes, including a dataset containing unpublished drafts.

On the Linux application host, stage `scripts/sync_search.py` as `megalith-ops/sync_search.py`.
Run `python3 megalith-ops/sync_search.py` from the deployment directory to inspect the local
source and [local RabbitMQ queues](../scripts/README.md#search-maintenance). With the search image
available locally, `python3 megalith-ops/sync_search.py --apply` recreates the blog and search
containers in maintenance mode, invokes the rebuild once, checks its counts, and restores consumers
before writers. Use `--compose` for a different application Compose filename. If a rebuild request
loses its response, inspect the Meilisearch swap task and serving indexes before retrying.

## Build

### Requirements

- GraalVM 25.6 innovation release for JDK 25 using the HotSpot JVM, not the
  Espresso JVM
- Gradle through the included [Wrapper](../gradle/wrapper/gradle-wrapper.properties)
- Rust stable with 2024 edition support
- Bun 1.5.0 for workspace development, CI, and the frontend Docker builder
- Docker for OCI image builds

Example on macOS:

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/graalvm-25.6.5.1+4.1/Contents/Home
```

### Checks and Tests

```bash
python3 -m scripts.checks scripts
./gradlew build
# Docker is required for these separate Testcontainers suites.
./gradlew :micro-base-java:integrationTest :cache-java:integrationTest
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
# Auth integration tests require a dedicated, empty Redis 8 database.
CACHE_TEST_REDIS_URL=redis://127.0.0.1:6379/ \
  cargo test --locked -p micro-auth-rs --test code_store --test route_warmup -- --ignored
# Export CACHE_TEST_REDIS_URL and CACHE_TEST_AMQP_URL for the isolated login and broker tests.
cargo test --locked -p micro-auth-rs --test login_events -- --ignored
cargo test --locked -p megalith-messaging-rs --test shutdown -- --ignored
# Rust BaseClient and login publisher against the real Java application with Testcontainers.
python3 -m scripts.checks base-contract
# Isolated Redis, RabbitMQ and Meilisearch, with credentials from the Rust CI job.
python3 -m scripts.checks search-integration
# Requires a Redis 8 instance on localhost.
MICRO_SYNC_TEST_REDIS_URL=redis://127.0.0.1:6379/ \
  cargo test -p micro-sync-rs redis_store_round_trip_when_configured -- --ignored
bun install --frozen-lockfile
bun run frontend:check
```

`./gradlew build` covers unit tests, ArchUnit boundaries, and Spring test AOT processing.
The separate `integrationTest` tasks above are not attached to `build` or `check`.
The Java quality gate runs both integration tasks. Local [cache benchmarks](../libs/java/cache-java/BENCHMARK.md)
run separately. The Rust client contract check exercises authorization, password locking, article
detail, view counting and all three rebuild snapshot routes against isolated Java fixtures.
Pull requests run quality checks without publishing images or deploying. The blog startup integration
test boots the real application with MariaDB, Redis, and RabbitMQ, then checks health, draft creation,
collaboration initialization, and outbound trace propagation. To smoke-test the actual Native Image as well:

```bash
./gradlew :micro-base-java:nativeCompile
MICRO_BASE_NATIVE_EXECUTABLE="$PWD/micro-base-java/build/native/nativeCompile/micro-base" \
  ./gradlew :micro-base-java:integrationTest --tests '*BlogApplicationStartupIntegrationTest'
```

Rust checks cover formatting, linting, and service behavior; frontend checks cover linting, types,
tests, and SSR builds. The frontend uses `bun fmt` for formatting, `bun check` for all three
TypeScript projects and the Vize content mapper for Vue scripts and templates. A type-check smoke test verifies that invalid
scripts, templates, props, emits, component consumers, and Bun sources fail with diagnostics.
Oxlint uses the same locked version locally and in CI, with `tsrs-lint` enforcing Promise-handling
rules in TypeScript files. Vue files retain syntax lint and separate type checks; Oxlint's
type-aware backend does not currently cover their scripts.
See the [frontend type-checking guide](../micro-frontend-ts/docs/type-checking.md) for commands and upgrades.

### Native Executables

All seven production servers use ahead-of-time (AOT) compilation. Each OCI image runs one
native executable without a separately installed language runtime or compiler.

| Server applications | AOT build | Runtime in the executable |
| --- | --- | --- |
| `micro-base-java` | Spring AOT prepares the application; GraalVM Native Image compiles it to machine code. | GraalVM runtime and garbage collector |
| Gateway, Auth, Exhibit, Search and Sync (`-rs`) | Cargo invokes `rustc` with the release profile. | No managed runtime or tracing garbage collector required |
| `micro-frontend-ts` | Vite bundles the client and SSR code. [Bun AOT](../micro-frontend-ts/scripts/build-binary.ts) compiles the server with `compile.aot: true`. | Bun runtime and garbage collector, plus embedded client assets |

A standalone Bun executable can also run JavaScript with a JIT, so packaging alone does not
establish AOT. The AOT requirement applies to the SSR server, not the JavaScript that browsers
run to hydrate Vue pages.

```bash
# Java / GraalVM Native Image
./gradlew :micro-base-java:nativeCompile

# Rust
cargo build --workspace --release

# Bun workspace / frontend
bun run frontend:build
```

Java artifacts are written to each module's `build/native/nativeCompile/` directory. Rust artifacts
are written to `target/release/`; the frontend executable is written to
`micro-frontend-ts/dist/bin/megalith-frontend`.

### Application Images

Spring Boot Buildpacks build and publish each Java service as a GraalVM Native Image container. Set
`DOCKER_USERNAME` and `DOCKER_PWD` before running the task:

```bash
./gradlew :micro-base-java:bootBuildImage
```

The Rust and Bun services use multi-stage Dockerfiles:

```bash
docker build -t megalith-micro-auth-rs:latest -f micro-auth-rs/Dockerfile .
docker build -t megalith-micro-exhibit-rs:latest -f micro-exhibit-rs/Dockerfile .
docker build -t megalith-micro-search-rs:latest -f micro-search-rs/Dockerfile .
docker build -t megalith-micro-gateway-rs:latest -f micro-gateway-rs/Dockerfile .
docker build -t megalith-micro-sync-rs:latest -f micro-sync-rs/Dockerfile .
docker build -t mingchiuli/megalith-frontend:latest -f micro-frontend-ts/Dockerfile .
```

CI runs the checks for each language, including Java AOT validation and Redis-backed collaboration
tests, before building release images. Services are published independently and deployed in
dependency order, with the frontend following the gateway.

The [deployment workflow](../scripts/README.md#production-deployment) connects over WireGuard
and uses SSH to run Compose on the application host. The gateway uses the infrastructure
Compose file; the other six services use the application Compose file. The runner and SSH
deployment host require Python 3.9+; application container images do not need Python.

### Development

Run individual services with their development toolchains:

```bash
./gradlew :micro-base-java:bootRun
cargo run -p micro-auth-rs
cargo run -p micro-exhibit-rs
cargo run -p micro-gateway-rs
cargo run -p micro-search-rs
bun run frontend:dev
```

The frontend development server listens on `http://127.0.0.1:1919` and expects the gateway at
`http://127.0.0.1:8088`. For local HTTP login, run `micro-auth-rs` with
`MEGALITH_AUTH_COOKIE_SECURE=false`.

The development defaults use MariaDB, Redis, RabbitMQ, Meilisearch on port 7700 and
OpenObserve on port 5080. Supply the Meilisearch key to `micro-search-rs` and inject the
OTLP endpoints and authorization headers through the application environment.
For an existing blog database follow the [search rebuild procedure](#collaboration-compatibility-and-search-rebuilds)
and call `POST /inner/search/index/rebuild` on the local search service. Set
`MEGALITH_SEARCH_INDEX_MAX_TOTAL_HITS` for the largest search result set to paginate
(default one million).

### Recovery and login codes

Recycle-bin responses identify records by a SHA-256 `recoveryId` derived from their original
serialized Redis bytes. Missing or expired records return 404, and conflicting restores return 409.
New receipts expire seven days after deletion, independently of the content timestamp.
Legacy receipts without a deletion time retain the old cutoff. Restoring a draft creates a
new draft history generation, never a public publication. New deletion events also preserve
offline state and any separate working draft. Missing draft data in old receipts cannot be reconstructed.

Registration consumes the username-bound token once. A confirmed database rollback restores it
only if the key is still absent and only until the original Redis deadline. An ambiguous commit
does not reactivate the token; verify the account before issuing a replacement.

Login-code issuance reserves its Redis entry before delivery, compensates failed delivery using a
reservation identifier, and verifies/consumes each code atomically.
