# Megalith Micro

[![GraalVM](https://img.shields.io/badge/GraalVM-25.6%20Innovation-f29111.svg)](https://www.graalvm.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.2-6db33f.svg)](https://spring.io/projects/spring-boot)
[![Rust](https://img.shields.io/badge/Rust-2024-000000.svg)](https://www.rust-lang.org/)
[![Bun](https://img.shields.io/badge/Bun-1.5-000000.svg?logo=bun&logoColor=white)](https://bun.sh/)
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

**Reading.** VPS nginx terminates TLS and sends page requests to Vue SSR on Bun. Each render
has its own router, state and HTTP client. SSR and browser API requests both go through
[`micro-gateway-rs`](micro-gateway-rs/), which calls [`micro-auth-rs`](micro-auth-rs/) once
to resolve the destination and principal. Browser JavaScript never reads the HttpOnly tokens.

**Login.** Auth returns the profile and menu with the login response after local RabbitMQ
confirmation. Base records the login time asynchronously, so the browser does not wait
for a separate cross-border database write.

**Editing.** The browser buffers changes in IndexedDB. [`micro-sync-rs`](micro-sync-rs/)
merges Yjs updates with Yrs and shares them through Redis Streams, so editors can reconnect
to any replica. Base owns the working draft, revision history and published revision pointer
in MariaDB.

**Publishing.** Base commits the change and its outbox entry together. RabbitMQ delivers
confirmed events to independent consumers. [`micro-search-rs`](micro-search-rs/) updates
Meilisearch, [`micro-exhibit-rs`](micro-exhibit-rs/) invalidates cached article content,
and Auth invalidates permissions and routes on access changes. Exhibit checks the current
publication with Base on every detail request.

**Deployment.** All seven server applications [compile ahead of time (AOT)](docs/reference.md#native-executables):
GraalVM Native Image for Spring Boot, `rustc` for the five Rust services and Bun AOT for Vue SSR.
Each ships as a native executable in its own OCI image.
The diagram uses [module names, which can differ from Compose service names](docs/reference.md#deployable-applications).
Redis and RabbitMQ run alongside them on the US VPS. Cache, lock, editing and AMQP traffic
stay local; Base still reads its outbox from MariaDB on OpenWrt.

**Cross-border networking.** OpenWrt in mainland China opens a WSS connection to the US VPS.
The diagram marks the Great Firewall (GFW) at the mainland network boundary. Over this link,
VPS applications use WireGuard to reach router nginx, which proxies private TCP and HTTP services.
GitHub Actions deploys to the VPS over native WireGuard. Operators reach OpenWrt directly
on the home LAN or through a separate native WireGuard tunnel when away.

**DNS and TLS.** OpenWrt updates the public `home.chiu.wiki` address for WireGuard.
The same management names resolve to the router's LAN or tunnel address. The VPS and router independently
[renew their certificates](docs/reference.md#dynamic-dns-and-certificate-renewal) using DNS-01.

## Further reading

- [Service contracts and module boundaries](docs/reference.md) · [SSR and hydration](micro-frontend-ts/docs/ssr-architecture.md)
- [Build, test and run locally](docs/reference.md#build) · [Deployment and operations](scripts/README.md)
- [Database cutover](docs/migration/cutover.md) · [Collaboration upgrades and search rebuilds](docs/reference.md#collaboration-compatibility-and-search-rebuilds)
