# Megalith Micro

[![GraalVM](https://img.shields.io/badge/GraalVM-25.6%20Innovation-f29111.svg)](https://www.graalvm.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f.svg)](https://spring.io/projects/spring-boot)
[![Rust](https://img.shields.io/badge/Rust-2024-000000.svg)](https://www.rust-lang.org/)
[![Bun](https://img.shields.io/badge/Bun-1.4-000000.svg?logo=bun&logoColor=white)](https://bun.sh/)
[![License](https://img.shields.io/badge/License-Apache%202.0-blue.svg)](LICENSE)

Megalith Micro is a blogging platform where authors can edit together, save drafts, publish
immutable revisions and search their history. Readers get server-rendered pages, full-text
search and ranked recommendations.

Inspired by Zhiming Zhou’s *The Phoenix Architecture* (《凤凰架构》), the project follows a blog
from a monolith to a distributed system. The central design question is what needs to happen
in one transaction, and what can happen later. Publishing a revision and recording its event
must succeed together. Updating a search index or evicting cached content can be retried.

## Architecture

[![Megalith Micro: browser and SSR requests share one authorization gateway. Seven applications connect to private data services through WireGuard.](docs/architecture.svg)](docs/architecture.svg)

**Reading.** VPS nginx terminates TLS and sends page requests to Vue SSR on Bun. Each render has its own router,
state and HTTP client. SSR prefetch and browser API requests use the same Rust gateway.
For each routed request, Auth resolves the destination and principal in one call. The gateway
passes that identity to the selected service; browser JavaScript never reads the HttpOnly tokens.

**Editing.** The browser buffers changes in IndexedDB. Sync merges Yjs updates with Yrs
and shares them through Redis Streams, so editors can reconnect to any replica. Base owns the
working draft, revision history and published revision pointer in MariaDB.

**Publishing.** Base commits the change and its outbox entry together. RabbitMQ delivers
confirmed events to independent consumers. Search updates Meilisearch projections, Exhibit
invalidates published content, and Auth invalidates permissions and routes on access changes.
Article details still resolve the current publication from Base.

**Deployment.** Each application ships as a native executable in its own OCI image:
GraalVM Native Image for Spring Boot, Rust release binaries and a standalone Bun server.
Redis runs alongside them on the US VPS, keeping cache, lock and editing traffic local.

**Cross-border networking.** OpenWrt in mainland China opens a WSS connection to the US VPS.
The diagram marks the Great Firewall (GFW) at the mainland network boundary. Over this link,
VPS applications use WireGuard to reach router nginx, which proxies private TCP and HTTP services.
For deployment, GitHub Actions connects to the VPS; for administration, the operator connects
directly to OpenWrt. Both use native WireGuard, independent of the application tunnel.

**DNS and TLS.** OpenWrt updates the public `home.chiu.wiki` address for WireGuard.
Management names resolve privately inside the tunnel. The VPS and router independently
[renew their certificates](docs/reference.md#dynamic-dns-and-certificate-renewal) using DNS-01.

## Further reading

- [Service contracts and module boundaries](docs/reference.md) · [SSR and hydration](micro-frontend-ts/docs/ssr-architecture.md)
- [Build, test and run locally](docs/reference.md#build) · [Deployment and operations](scripts/README.md)
- [Database cutover](docs/migration/cutover.md) · [Collaboration upgrades and search rebuilds](docs/reference.md#collaboration-compatibility-and-search-rebuilds)
