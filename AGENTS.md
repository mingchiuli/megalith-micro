# AGENTS.md - Megalith Micro

Read [README.md](README.md) for the system overview and [the technical reference](docs/reference.md)
for contracts, module boundaries and build instructions. These rules govern changes to the repository.

## Maintainability and documentation

- Keep `main.rs` focused on configuration, wiring and shutdown. Put service-specific background
  policies in the owning application module behind existing ports. Keep Redis, HTTP and broker
  details in adapters. Do not introduce a shared scheduler for one service.
- Give each long-running task an owner, a stop signal and a bounded shutdown path. Avoid
  overlapping periodic runs. Cache warmups must use the normal read and eviction contract,
  never bypass a required fresh read or extend authorization beyond its validity.
- Put external-service tests under the module's `tests/` directory. Use isolated fixtures,
  observe outcomes with bounded waits, and run ignored suites explicitly in CI. Cover failures,
  recovery and shutdown when changing background tasks.
- Keep the root README short: project background, one complete [system diagram](docs/architecture.svg),
  the main flows and links. Update the diagram alongside changes to service ownership, traffic,
  event delivery or trust boundaries. Check the rendered diagram and relative links. Keep commands,
  configuration tables and migration procedures in the reference or the relevant runbook, not
  duplicated in the overview.

## Toolchain

- Java 25 (GraalVM 25.6 Innovation HotSpot), Spring Boot, Hibernate ORM, Redisson and Caffeine.
  Use the checked-in Gradle Wrapper. The root `build.gradle.kts` configures all Java subprojects
  and pins the Hibernate enhancer separately from the Spring Boot BOM.
- Java module directories and Gradle subprojects use the `-java` suffix. Rust 2024 directories,
  Cargo packages, image names and executable names use `-rs`. The frontend directory and Bun
  package use `-ts`. Do not infer Compose service names or Maven coordinates from these suffixes.
- Bun 1.5.0, Vue 3, and Vite for the standalone `micro-frontend-ts` service; `bun check` with the
  Vize content mapper checks TypeScript and Vue types. The frontend Docker builder uses Bun 1.5.0.

`JAVA_HOME` must point to a GraalVM HotSpot JDK, not the Espresso JVM. On macOS, for example:

```bash
export JAVA_HOME=/Library/Java/JavaVirtualMachines/graalvm-25.6.5.1+4.1/Contents/Home
```

## Checks and Commands

```bash
python3 -m scripts.checks scripts
./gradlew build
./gradlew :micro-base-java:test
# Separate Testcontainers suites; requires Docker, not included in build/check.
./gradlew :micro-base-java:integrationTest :cache-java:integrationTest
./gradlew :micro-base-java:nativeCompile
cargo fmt --all -- --check
cargo clippy --workspace --all-targets -- -D warnings
cargo test --workspace
# Requires Redis 8 on 127.0.0.1:6379.
MICRO_SYNC_TEST_REDIS_URL=redis://127.0.0.1:6379/ \
  cargo test -p micro-sync-rs redis_store_round_trip_when_configured -- --ignored
bun install --frozen-lockfile
bun run frontend:check
bun run frontend:build
```

Java tests include ArchUnit and Spring AOT processing; keep reflection and runtime hints in sync.
Keep all seven production servers ahead-of-time (AOT) compiled: GraalVM Native Image for Java,
`rustc` release builds for Rust, and Bun AOT (`compile.aot: true`) for Vue SSR. A standalone Bun
executable alone does not guarantee AOT. Each OCI image must run without a separate JVM, JRE,
Rust toolchain, Node.js or Bun installation, or source tree.

## Repository Shape

| Area | Modules | Responsibility |
| --- | --- | --- |
| Java application | `micro-base-java` | GraalVM native user and blog domains |
| Rust applications | `micro-gateway-rs`, `micro-sync-rs`, `micro-search-rs`, `micro-auth-rs`, `micro-exhibit-rs` | Gateway, collaboration, search projections, authorization and presentation |
| Frontend | `micro-frontend-ts` | Vue SSR, hydration, and embedded static assets |
| Shared Java | `common-contract-java`, `common-arch-java`, `common-native-hints-java` | Shared contracts, architecture tests, and native hints |
| Cache | `cache-rs`, `cache-java` | Moka or Caffeine L1, Redis L2, and distributed eviction |

Keep deployable applications at the root and shared libraries in `libs/java/` and `libs/rust/`.
The frontend is an independent Bun workspace outside Gradle and Cargo. Dependency versions belong
in `micro-frontend-ts/package.json` and the single root `bun.lock`; do not reintroduce a Bun
`catalog`, because Dependabot's `bun` ecosystem skips `catalog:` references.

## Deployment boundaries

- Use `scripts/deploy.py` for the Rust service list and deployment order. Rust directories,
  CI inputs, and Compose service keys match. For example, `micro-search-rs` builds
  `megalith-micro-search-rs` and uses the Docker alias `search.svc.chiu.wiki`.
  Keep `deploy.py` usable as standalone Python on the SSH host, without a repository checkout.
- On the application host, the gateway, Redis and RabbitMQ use `docker-compose.infrastructure.yml`.
  Deploy only the named application; never prune orphans across the two Compose files.
  Other applications use `docker-compose.yml` and reach `redis.svc.chiu.wiki` and
  `mq.svc.chiu.wiki` on the shared Docker network. Do not publish Redis or AMQP on the host or router.
  Nginx and wstunnel are independent projects. Never start the router's data services as local dependencies.
- Compose owns service URLs. Use Docker aliases under `svc.chiu.wiki` for application calls and
  the host's private DNS under `infra.chiu.wiki` for remote dependencies. Set `MEGALITH_DNS` on
  the host for container DNS; do not overwrite endpoint variables in `scripts/deploy.py`.
  Use GitHub Actions secrets (`WIREGUARD_CONFIG`, `HOST`, `PORT`) for the runner's tunnel and
  SSH destination. Do not commit real public or private IPs, peer configurations, credentials
  or router deployment files.
  Use `.test` hostnames or documentation addresses for fixtures. Never print rendered secrets.
- Follow [search maintenance](scripts/README.md#search-maintenance) for index rebuilds. Query
  the local broker with `rabbitmqctl`, not the management API. Missing statistics are not empty
  queues. Check remote OpenObserve on first release. Never retry an ambiguous index swap automatically.

## Cross-border request budgets

- Review the **frontend action**, including SSR, hydration, route guards, retries and ticket
  renewal. Count SQL executions and Meilisearch requests separately from local RPCs, Redis,
  transaction control, background work and writes. Parallel calls still count.
- Aim for zero remote reads on a valid local cache hit and one statement per required live
  projection. Use purpose-specific read ports, narrow columns and bounded batches. Never load
  drafts or bodies just to check ownership. Keep pagination totals, ordering, zero counts and
  tenant filters intact. Do not fetch related rows in a loop.
- Keep real-time authorization, revision checks, history generations, transaction isolation
  and outbox semantics stronger than latency targets. Never merge independently recoverable
  writes merely to meet a budget. Document exceptions and test changed read paths against the
  real adapters, including misses, invalidation and stale-data cases. See the
  [request budgets](docs/reference.md#cross-border-request-budgets).

## Architecture Invariants

1. **Single-pass authorization.** `micro-gateway-rs` calls `POST /inner/auth/route` once. The auth
   service returns the target host/port and a Base64URL principal in `X-Megalith-Principal`; business
   services trust that header and never re-derive identity from cookies.
2. **SSR and browser traffic are separate.** SSR prefetch uses `SSR_API_BASE_URL` through the gateway.
   Browser API and WebSocket traffic goes through nginx and the gateway. Access and refresh tokens
   stay in HttpOnly cookies; browser code must not read or persist them. SSR requests must create
   isolated Router, Pinia, i18n, head-management, and HTTP state.
3. **Stateless collaboration.** `micro-sync-rs` replicas coordinate through shared Redis Streams and
   state for documents, awareness, snapshots, presence, leases, and compaction. Do not add sticky
   session or room ownership assumptions.
4. **Cache contracts own cache keys.** Only `micro-exhibit-rs` and `micro-auth-rs` annotate business
   reads with Rust `#[cache]` (Moka L1, Redis L2). Java starter `@Cache` methods must go through
   the Spring proxy (Caffeine L1, Redis L2). Keep Rust contracts compatible with `CacheKeyFactory`:
   `<namespace>:v<version>:<sha256(canonicalTypedArgs)>`. Increase the explicit version for
   incompatible contracts.
5. **Eviction is exact and broadcast.** Data owners publish changes through their transactional
   outbox. Cache owners consume those RabbitMQ events. Derive eviction keys from the same
   descriptors as reads, acquire the same distributed key locks, delete exact Redis keys,
   invalidate local L1, and broadcast through confirmed RabbitMQ fanout or a Redis reliable
   topic. Do not use reflective method lookups for eviction.
6. **Ports and adapters.** Core Java code uses `domain`, `application.model`,
   `application.port.in`, `application.port.out`, `application.service`, `adapter.in.*`,
   `adapter.out.*`, and `config`. `domain` and `application` are framework-free and never name
   service HTTP contracts; services carry no Spring annotations and are declared as
   beans in `config`, which is the only place that knows every implementation. Adapters may use
   frameworks, but never depend on `config` or on the opposite adapter direction. `common-arch-java`
   defines these rules once and every application's layering test runs them. A paged use case
   returns the core `application.model.Page`; the adapter that renders the response builds the
   shared `common-contract-java` `PageAdapter` envelope from it. `*HttpServiceWrapper`
   classes unwrap `RemoteResult.requireSuccess(...)` behind directory/gateway ports. Spring Data
   repositories and JPA entities belong under `adapter.out.persistence`. Messaging adapters translate
   shared queue envelopes into application commands; `domain` and `application` never depend on the
   shared `common-contract-java` `message` package. Domain models do not depend on aggregate `*Snapshot`
   transport projections; adapters own those conversions. Shared enums, value objects, and application
   read projections remain allowed.
7. **Transaction boundary.** Services prepare inputs across reads without a transaction.
   Transactional persistence adapters (including existing `*Wrapper` classes) do only writes and
   the matching outbox insert in one short transaction and never query back. Do not add
   `@Transactional` to services or repository reads to transactional writers. `common-arch-java` identifies
   writable persistence transactions from method/class annotations and checks reachable Spring Data
   repository calls, including persistence helpers and method references, regardless of class names.
   Read each user-access, role-authorization, or blog-editor projection in one read-only
   `REPEATABLE_READ` persistence transaction. Initialize collaboration rooms after the editor read returns.
8. **Transactional outbox.** User and blog changes commit to `m_outbox_event` before confirmed
   RabbitMQ publication. Cache eviction and Meilisearch indexing consume those events. User
   deletion uses `UserDeletedMessage` on its dedicated fanout exchange. The blog domain in
   `micro-base-java` consumes it to delete blogs owned by those users. Never publish domain events
   outside the outbox.
9. **JPMS.** `cache-java` exports only its public `annotation`, `handler`, and `key` packages. A new
   public package needs an `exports` entry; downstream JPMS modules require `wiki.chiu.micro.cache`.
   Internals follow the application layout: `application` and `application.model` hold shared
   entries, payloads, lock names, and the metrics facade, `adapter.in.*` holds the read-through
   aspect and the eviction listeners, `adapter.out.*` holds key generation and the Redis and
   eviction adapters, and `config` holds auto-configuration, properties, conditions, contract
   validation, and the runtime hints registered through `META-INF/spring/aot.factories`.
10. **Native and AOT reachability.** Types used through reflection, serialization, HTTP interfaces, or
    native-image initialization need the matching Spring AOT/runtime hints. Declare HTTP payload
    binding hints in the application's `config/CustomRuntimeHints` with
    `BindingReflectionHintsRegistrar`; keep runtime-hint registration out of `adapter.in.http`.
    Shared third-party compatibility hints belong in `common-native-hints-java` under
    `wiki.chiu.micro.common.nativehints`, discovered through `META-INF/spring/aot.factories`.
    Keep cache-specific hints in `cache-java`. The shared hints artifact and cache starter publish
    together at the same `cacheVersion`; preserve that dependency in the starter's POM and JPMS descriptor.
11. **Observability.** Java, Rust, Bun, gateway, and sync services export correlated OpenTelemetry
    traces, metrics, and logs; preserve existing trace-context propagation when adding boundaries.
12. **External Lua sources.** Redis scripts live in standalone `.lua` files. Java reads them as
    classpath resources and registers the required Native Image resource hints; Rust loads them with
    `include_str!`. Never embed Lua bodies in Java or Rust string literals, and do not require a
    source tree beside a production executable.
13. **CI and rewritten history.** A force-push event may provide a `github.event.before` SHA that is
   no longer reachable. `fetch-depth: 0` does not fetch deleted objects. Workflows diffing event SHAs
   must verify `git cat-file -e "$BEFORE^{commit}"` and use a conservative full-build path when it
   is missing. Do not rewrite shared history without explicit approval, a complete `git bundle` backup,
   and `--force-with-lease`; old commit URLs, PR refs, caches, and local stashes may retain old objects.
14. **Rust boundaries match service responsibilities.** `micro-sync-rs` keeps protocol and state in
    `domain`, orchestration and store traits in `application`, Axum delivery in `adapter.inbound`, and
    Redis connections, errors, keys, Stream IDs, workers, and Lua calls in `adapter.outbound.redis`.
    Inbound adapters call `RoomManager` rather than the concrete store. `micro-search-rs` keeps article
    projections in `domain`, query and rebuild orchestration in `application`, and HTTP, Redis,
    Meilisearch, and RabbitMQ in `adapter`. Declare Rust modules in same-name `.rs` files.
    Shared OTLP providers and W3C header propagation live in `libs/rust/otel-rs`. `micro-gateway-rs` remains a
    transport-oriented edge service: authentication belongs to `client`, no-I/O forwarding rules
    belong to `proxy`, and handlers/middleware coordinate them without an artificial domain layer.
15. **Common packages.** `micro-base-java` owns the `web`, `auth.web`, `rpc`, `observability`,
    `export`, `messaging`, `scheduling`, and `outbox` packages under `wiki.chiu.micro.common`.
    Register their auto-configurations in the base application's `AutoConfiguration.imports`.
    The outbox package retains its domain, application, adapters, and configuration.
    `common-contract-java` groups contracts
    directly under `wiki.chiu.micro.common` by kind, one package per kind: `result` for response
    envelopes, `error` for error codes, `exception` for the runtime exception types that carry
    them, `message` for outbox payloads, `model` for cross-service projections, `enums` for shared
    domain enumerations, `constant` for shared constants, `page` for the paging envelope,
    `security` for the trusted principal and internal headers, and `validation` for reusable
    request validators. Every package carries a `package-info.java`; do not recreate the retired
    `wiki.chiu.micro.common.lang` bucket.
    `common-arch-java` owns `wiki.chiu.micro.common.arch` and holds the shared ArchUnit rules that define
    the application layout every service is verified against.

## Transaction review findings (2026-11-19)

The user and blog writers reviewed follow rules 7 and 8 for explicit repository reads and
outbox inserts. The base migration addresses the four findings below. The MariaDB integration suite includes regression checks.

| Path | Finding |
| --- | --- |
| [RoleServiceImpl.saveOrUpdate](micro-base-java/src/main/java/wiki/chiu/micro/user/application/service/RoleServiceImpl.java) → [RoleWrapper](micro-base-java/src/main/java/wiki/chiu/micro/user/adapter/out/persistence/RoleWrapper.java) | A rename prepares the old and new role codes for eviction. The update matches only the role ID. Concurrent renames can omit the actual previous code from the later outbox event and leave its navigation cache stale. Include the expected old code in the write condition. |
| [MenuServiceImpl.delete](micro-base-java/src/main/java/wiki/chiu/micro/user/application/service/MenuServiceImpl.java) and [RoleDataPermissionServiceImpl.saveDataPermissions](micro-base-java/src/main/java/wiki/chiu/micro/user/application/service/RoleDataPermissionServiceImpl.java) | Menu deletion checks for children before the write. Permission replacement checks that the role exists before the write. Concurrent child creation or role deletion can leave orphan rows under the repository's entity mappings. The corresponding parent references are scalar IDs without mapped foreign keys. |
| [OutboxStoreAdapter.status](micro-base-java/src/main/java/wiki/chiu/micro/common/outbox/adapter/out/persistence/OutboxStoreAdapter.java) | Separate READY and PAUSED counts can both return zero if a paused event resumes between reads. Blog index maintenance uses both counts to decide whether the outbox is empty. Compute them in one aggregate query or one repeatable-read snapshot. |
| [UserIdentityWrapper](micro-base-java/src/main/java/wiki/chiu/micro/user/adapter/out/persistence/UserIdentityWrapper.java) | Lock and unlock counters increment before commit. A rollback leaves the metrics counting changes that never committed. Record successful transitions after commit. |

## Java simplification

- Test observable behavior, not delegation or the identity of a stubbed return value. Prefer
  real HTTP/client contract checks over matching annotation strings. Keep checks for binding
  or framework metadata that the end-to-end path does not exercise.
- Share test wiring and fixtures within a boundary. Parameterize cases that enforce the same
  rule, keeping the inputs and expected outcomes visible. Run performance benchmarks separately
  from correctness tests; do not gate correctness on local benchmark infrastructure.
- Remove a regression test only when its behavior has been retired or is covered elsewhere.
  Identify the replacement coverage. Preserve authorization, redaction, concurrency, rollback,
  outbox, cache invalidation, query budgets, cross-language contracts and native startup checks.
- Prefer records for immutable values and private nested records for single-owner details.
  Reuse DTOs only when meaning, lifecycle and boundary match. Add builders only when construction
  benefits from them. Before removing one, check callers, published APIs, binding, reflection and
  AOT hints; do not replace explicit code with a new code-generation dependency.
- Give each interface a boundary or policy to protect. Remove redundant pass-through layers,
  not ports, conversion boundaries, proxy interception or transaction isolation. Verify all
  deployed consumers and the rollback plan before retiring a compatibility path.

## Code Style

- Review affected Java files individually. Put data conversion in dedicated `*Convertor` classes
  in the adapter that owns the boundary (requests/responses, RPC, messages, persistence entities,
  and search documents). Use the `convertor` package for persistence conversion. Do not scatter
  field copying across handlers, listeners, services, repositories, or domain models. Core-only
  model conversion belongs in framework-free `application.service.*Convertor` collaborators;
  preserve business decisions and orchestration in services. Do not introduce `*Mapper` or
  `*Converter` names for application data conversion. Framework SPI
  implementations such as Spring Security `AuthenticationConverter` retain framework naming.
  Convertors do not call repositories, remote services, or infrastructure stores, and do not own
  transactions. Request convertors may parse and validate the incoming request.

- Java uses 4-space indentation, sorted imports, no unused imports, and the surrounding method and
  comment order. Preserve Chinese Javadoc conventions in the user domain.
- In user profile edits, a missing or empty password means to keep the existing password.
- A Java source file's physical directory must match its declared package in both `src/main/java`
  and `src/test/java`; Gradle may compile mismatches, but JDTLS reports them as errors.
- Base RPC records live alongside their interfaces in each domain’s `adapter.in.http.contract`
  package. Preserve hand-written builders used by clients or framework binding.
- Nullability uses `org.jspecify` `@NonNull`. Jackson is Jackson 3's `tools.jackson.databind.JsonMapper`,
  not `com.fasterxml.jackson`.
- Server WebMVC is functional: use `*Handler` with `RouterFunctions`, keep internal routes under
  `/inner/...`, and have base internal handlers implement the annotated interfaces in
  `adapter.in.http.contract`.
  The Rust search service owns its contract. Its Java clients declare their HTTP interfaces and
  payload records under `adapter.out.http.search`. Keep client
  paths such as `/role/authorizations` aligned with server routes such as `/inner/role/authorizations`.
- Rust changes follow Rust 2024 conventions and must pass `rustfmt`; preserve existing async, error,
  and tracing patterns.
- Frontend TypeScript and Vue changes follow existing patterns, Oxlint, and `bun fmt`. Run
  `bun run frontend:check` before committing frontend changes. `bun check` checks the app, Vitest, and
  Bun projects; app/Vitest use the Vize `.vue` content mapper with `--runExternalCode`. Launch
  through `bun --bun check` so mapper subprocesses also use Bun in the build image. Keep the
  compiler and mapper versions pinned, and run `bun run --filter megalith-frontend-ts test:type-check`
  when upgrading either. Do not add a wildcard `*.vue` module declaration that erases component
  props or hides missing mapper coverage. Keep `verify` as the full-check script name.
  Run lint through the package script: it selects the workspace `tsrs-lint` backend, enables
  external Vue mappers, and denies warnings. CI uses the same lockfile-installed Oxlint. Its
  type-aware rules cover TypeScript files; Oxlint currently skips `.vue` for type-aware linting.
  Run `test:lint` when changing the lint backend or configuration.
- Keep comments short and explain non-obvious decisions only. Avoid unrelated refactors.

## Commits

- Use Conventional Commits: `feat`, `fix`, `refactor`, `test`, `chore`, or `build`.
- Write an imperative, concise subject followed by a short body when needed.
- Do not add AI attribution or `Co-Authored-By` trailers. Claude Code attribution stays disabled in
  the ignored `.claude/settings.local.json` with empty `attribution.commit` and `attribution.pr`.
- Do not push or rewrite shared history unless explicitly requested.
