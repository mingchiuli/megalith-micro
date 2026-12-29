# SSR Architecture

## Request flow

1. The Bun server receives the browser request and creates a request-scoped application.
2. The incoming `Cookie`, `Accept-Language`, and origin are passed to that application only.
3. Vue Router resolves the route. Protected routes load the menu and current user before rendering. On `/`, `/blogs` and `/blog/:id` a cookie is only a hint for showing the admin link; it does not trigger session restoration or grant access.
4. Route components run `onServerPrefetch`, call `micro-gateway-rs` using `SSR_API_BASE_URL` (the shared Docker network in production, loopback by default locally), and place results in `ssrDataStore`.
5. Vue renders HTML; Unhead renders metadata; Pinia state is serialized with `devalue`.
6. The browser restores that state and hydrates the existing HTML without repeating initial API calls.

Request-scoped Router, Pinia, i18n, HTTP interceptors, cookies, and refresh promises prevent data from leaking between concurrent users.

## Data boundaries

Public blog lists, blog detail, statistics, registration checks, and initial administration tables are prefetched. Subsequent searches, pagination, dialogs, writes, downloads, and uploads remain client interactions.

User and authority lists request `bootstrap=true` to include their independently authorized directory in the same SSR response. Hydration consumes the combined result once. Legacy responses still use the separate directory GET.

Initial browser navigation reuses the SSR menu. Assigning a new article ID within the same
editor does not refresh it either. Subsequent private navigations refresh in the background.
The AI model directory loads on opening the model selector, not on mounting the editor shell.
Ollama loads when a generation starts. A workflow has its own abort signal and checks
the edit snapshot before applying results. Cancellation, unmount and loss of authorization
discard pending output; streaming Markdown updates are batched.

SSR fills slots in one pass over the original template so article text and serialized state
are never interpreted as replacement strings. Search snippets render as escaped Vue text and
attribute-free emphasis nodes. Articles, previews and AI output share `md-editor-v3`, local
Highlight.js and one HTML sanitizer. Vite emits optional extensions as same-origin assets;
the SSR preload walk skips URL-only assets. Math and chart engines load according to the
preview content, without remounting the collaborative document. Comments remain external.

The server renders the editor shell only. After mount, the browser loads the editor module in parallel with the snapshot and initial WebSocket ticket. New drafts request both via `POST /sys/blog/draft/new?bootstrap=true`. Assigning the returned ID in the URL keeps the form mounted and consumes the matching response once. An identity-only response opens that draft through the usual ticket endpoint; a ticket-only response still requires the editor GET. The ticket never enters Pinia, SSR HTML or local drafts. CodeMirror, Yjs, AI model discovery and third-party comments remain client-only.

## Authentication

`micro-auth-rs` issues `megalith_access_token` and `megalith_refresh_token` as HttpOnly cookies. For browser HTTP requests, the gateway derives the internal Bearer credential exclusively from the access cookie. The frontend forwards cookies during SSR, captures refreshed `Set-Cookie` headers, and sends them back with the HTML response.

Login and refresh responses contain no token data. Access and refresh tokens are transported only through HttpOnly cookies and are never persisted in `localStorage`.

Only the gateway's `401` challenge `Bearer error="invalid_token"` permits one refresh and replay.
Business denials and rejected read codes do not trigger a session refresh. An SSR article access
denial hydrates as `null`, not an exception or credentials. Transient failures can retry on mount.
Only rejected refresh credentials or an explicit account denial expire the session. Temporary
refresh failures propagate unchanged. A failed private bootstrap does not enter the protected
view: initial navigation shows a retry page (HTTP 503), while SPA navigation stays put.

Cookie-authenticated requests are checked against the configured frontend origin at the gateway. Production cookies default to `Secure` and `SameSite=Strict`; local HTTP development must set `MEGALITH_AUTH_COOKIE_SECURE=false` for `micro-auth-rs`.

## Observability

The Bun process initializes OpenTelemetry before `Bun.serve`. A native request wrapper extracts W3C context and creates HTTP server spans, `ssr.render` records the Vue render, and server-side Axios calls create HTTP client spans that propagate the same context to `micro-gateway-rs`. Hydrated browser API and WebSocket traffic bypasses the SSR server and starts at the gateway; the browser does not send telemetry directly to the private APM endpoint.

The service exports OTLP/HTTP Protobuf traces, metrics, and logs. Metrics include HTTP client/server durations, Bun CPU/RSS/uptime, JavaScriptCore heap measurements, event-loop delay, plus `ssr.render.duration`, `ssr.render.requests`, `ssr.render.errors`, and `ssr.render.active`. Bun does not expose the V8 GC and Node event-loop-utilization semantics, so those metrics are intentionally absent. Application logs are written as structured JSON to stdout and exported with active trace and span identifiers. Cookies, tokens, request bodies, and serialized Pinia state are not recorded. Dynamic SSR paths are normalized to Vue route patterns, and inbound query values are redacted.

`OTEL_EXPORTER_OTLP_ENDPOINT` defaults locally to `http://127.0.0.1:5080/api/default` and configures the base endpoint for all signals, while `OTEL_SERVICE_VERSION` identifies the deployed Git commit. New root traces default to the parent-based trace ID ratio sampler at `0.05`; standard signal-specific `OTEL_*` variables can override the endpoint, exporter, sampler, batching, and export intervals. `/actuator/health` is excluded from tracing.

On `SIGTERM` or `SIGINT`, readiness changes to 503, `Bun.serve` stops accepting requests, active connections receive up to ten seconds to finish, and all three OTel providers shut down and flush before the process exits.

## Status, caching, and failure behavior

- Unknown routes return a rendered 404 with HTTP status 404.
- Authentication redirects are HTTP 302 responses during SSR.
- HTML responses use `Cache-Control: private, no-store` because they may contain user-specific state.
- Fingerprinted assets are immutable and cached for one year.
- Other embedded public assets are cached for one hour. Responses of at least 1 KiB with compressible content types are gzip-compressed when the client accepts gzip; HEAD returns the corresponding headers without a body.
- Server HTML declares every stylesheet the rendered route needs before the first paint: production expands the rendered modules through the Vite client manifest, development resolves the same set through the Vite module graph. Routes must never depend on JavaScript-injected CSS for their initial paint, otherwise slow connections flash unstyled controls.
- Initial prefetch failures render the route with its default state and are logged with the route and prefetch key; interactive request failures use the existing Element Plus notification behavior.
- The standalone executable is compiled with `NODE_ENV=production` so Vue's production build is bundled; a development build rethrows inside its error handler and would terminate the SSR process.

## Deployment

The multi-stage Docker build runs Vite under Bun and uses Bun AOT to compile `dist/bin/megalith-frontend`, a standalone executable containing the Bun runtime, server code, SSR bundle, and client assets. The Debian runtime image copies only that executable and contains no Node, Bun CLI, `node_modules`, or server source.

The generated entry resolves embedded assets relative to its own directory, since AOT preserves module paths. The build checks Bun's input metadata for browser-only packages rather than relying on a separate source map. The SDK's HTTP instrumentation is applied directly to the built-ins because AOT can bypass runtime module-load hooks. Run both SSR and OTLP smoke tests against the compiled binary when upgrading Bun.

CI injects `OTEL_SERVICE_VERSION=<git-sha>`. Production Compose supplies `SSR_API_BASE_URL=http://gateway.svc.chiu.wiki:8088`, `OTEL_EXPORTER_OTLP_ENDPOINT=http://observe.infra.chiu.wiki:5080/api/default` and the ingestion authorization header. The frontend resolves the gateway through a Docker network alias and reaches OpenObserve over WireGuard.

CI verifies lint, unit tests, type checking, both Vite builds, standalone SSR behavior, all three OTLP signals, W3C propagation, Bun runtime metrics, and graceful shutdown before publishing `mingchiuli/megalith-frontend:latest`.

Deployment records the previous local image ID, pulls `latest`, recreates the Compose service, and waits for its container health check. If the health check fails or times out, the workflow prints the container logs and exits with a failure; it does not restore the previous image or container. After a successful health check, the previous local image is removed when its ID differs from the current image. No SHA image tag is pushed.

## Collaboration authorization and recovery

New article IDs are allocated only after browser mounting; SSR never creates drafts. The editor URL
contains that ID, and article/epoch changes recreate editor state. Ticket responses contain `ticket`,
`roomId`, `collaborationEpoch`, and `expiresAt` (Unix milliseconds). A ticket renews 15 seconds before
expiry by reconnecting the same Y.Doc; expiry or denied renewal pauses editing. Access and refresh
cookies remain HttpOnly. A changed epoch stores the old content as a recovery copy and loads the
current article into a separate document. Version 1 metadata and Yjs draft keys remain readable as
recovery copies and are not automatically merged into the current epoch. Without IndexedDB,
recovery copies remain in memory until the editor is closed.

Recovery replays existing IndexedDB update logs in a read-only transaction; only a live editor
attaches `IndexeddbPersistence`. WebSocket connection and reconnection immediately exchange
state vectors. An idle session also requests a repair every 20 seconds, below the provider's
30-second watchdog. This does not change the ticket deadline or delay normal incremental updates.

Autosaves update the server working draft even when its title, description, or content is still
empty. Explicit version saves and publication require all three fields to be nonblank.
Publish reuses the mounted editor's last successful version only when the article, epoch,
draft revision and full edit snapshot match. Explicit saves still create versions. Each new
ticket replaces the previous renewal timer. A healthy tab returning to the foreground with
more than 15 seconds remaining keeps its connection and original deadline.

Version previews and comparisons cancel obsolete reads. Large comparisons run in a disposable
worker, with time and edit-distance limits and 200 rows per page. When the budget is exceeded
or the worker is unavailable the dialog shows both originals instead of an incomplete diff.
