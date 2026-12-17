# Megalith Cache Starter

`megalith-cache-spring-boot-starter` provides Caffeine L1 caching, Redis L2 caching, per-key
single-flight loading, and replica-wide exact eviction. It is a JPMS module and supports Spring AOT
and GraalVM Native Image.

## Module Structure

| Package | Responsibility |
| --- | --- |
| `annotation`, `handler`, `key` | Published API: the `@Cache` annotation, the eviction and key-registry ports, and the cache identity and key-generation contracts. These are the only exported packages. |
| `application`, `application.model` | Cache entries, eviction payloads, lock naming, and the framework-free metrics facade shared by the adapters. |
| `adapter.in.aop` | Inbound AOP adapter that serves annotated methods from Caffeine L1 and Redis L2. |
| `adapter.in.messaging` | Inbound listeners that apply broadcast evictions to this replica's local cache. |
| `adapter.out.eviction`, `adapter.out.key`, `adapter.out.redis` | Outbound exact key deletion and confirmed eviction broadcast, canonical key generation, and the tracked-key registry. |
| `adapter.out.metrics` | Micrometer implementation of the metrics facade. |
| `config` | Auto-configuration, `megalith.cache` properties, transport conditions, cache contract validation, and Native Image reachability hints. |

Only `annotation`, `handler`, and `key` are part of the published API. A contract version bump is
required for changing a namespace, version, key, or payload shape; moving internal packages is not.

The starter includes `megalith-native-hints` as a transitive dependency for shared Netty native-image
compatibility. Both artifacts use the same version and are published together by the `cache-v*`
release workflow. Caffeine, cache payload, listener, and Lua hints remain in this module.

## Contract

Applications declare a stable cache identity independently of Java class and method names:

```java
@Cache(namespace = "auth-user-access", version = 1, ttl = 30, timeUnit = TimeUnit.MINUTES)
public UserAccess getUserAccess(Long userId) {
    return userDirectory.findUserAccess(userId);
}
```

The key format is:

```text
<namespace>:v<version>:<sha256(canonical typed argument JSON)>
```

Namespaces use lowercase letters, digits, dots, and hyphens. A namespace and version pair may be
owned by only one cached method in an application; startup fails on reuse. Increase `version` for
every incompatible argument, serialization, or return-value contract change. Method renames do not
change keys.

Use the same `CacheDescriptor` constant for annotations and explicit eviction:

```java
public static final CacheDescriptor USER_ACCESS = new CacheDescriptor("auth-user-access", 1);

cacheEvictor.evict(Set.of(cacheKeyFactory.generate(USER_ACCESS, userId)));
```

Cached methods must pass through their Spring proxy. `null` is returned but never stored. L1 entries
receive 90-100% of the annotation TTL at insertion with the default `local.ttl-jitter=0.1`.
Promoting an L2 value starts a new local TTL, so local entries can remain after the corresponding
Redis value expires.

## Tracked Keys

Enable `trackKeys = true` for contracts whose callers cannot enumerate all cached arguments:

```java
@Cache(namespace = "blog-page", version = 3, trackKeys = true)
public PageAdapter<ArticleCard> findPage(Integer currentPage) {
    return loadPage(currentPage);
}

cacheEvictor.evict(cacheKeyRegistry.registeredKeys(new CacheDescriptor("blog-page", 3)));
```

`CacheKeyRegistry` is exposed in the public `handler` package. The registry stores exact keys in
`megalith:cache-java:key-leases:v2:<namespace>:v<version>`. Tracked L1 misses acquire the existing distributed key
lock and register before reading L2 or the source, keeping registration and promotion ordered with
eviction. L1 hits require no extra Redis call. Registry, remote-read, or remote-lock failures fall
back to the source without caching an untracked local value.

Directory membership survives explicit eviction and L2 expiry while another replica may still
retain an L1 value. The aspect renews only a live lease before cache creation or L2-to-L1 promotion.
A lease lasts twice the annotation TTL and never shortens an existing deadline. Tracked L2 writes
use an absolute deadline, and L1 lifetimes are bounded using a monotonic clock, so a late load or
unavailable registry cannot create an untracked entry.
A newly registered key whose first load fails or returns null is removed under the same lock.
Applications should evict large snapshots in bounded batches and retry the complete snapshot after
a partial failure. Bump the contract version when first enabling tracking on an existing cache.

Expired registrations are excluded from enumeration and pruned in batches of 256 every minute.
The entire registry key expires after its last lease, including when its owning process stops.
The built-in `register` method uses a 30-minute value TTL, producing a 60-minute lease.
Cache integrations should use the TTL-aware `registerLease` and `renewLease` methods.
Custom registries without lease support bypass tracked caching rather than risk unsafe eviction.

After complete Redis data loss, restart all application replicas using tracked caches to clear L1.
If only a directory was lost, stop those replicas and invalidate the exact remaining L2 keys for
that namespace/version before restarting. New loads recreate directory membership.

## Required Beans

The application must provide a configured `RedissonClient` bean. The starter intentionally does not
own Redis addresses, credentials, topology, or client lifecycle. A Spring Boot `JsonMapper` is also
required and is provided by `spring-boot-starter-jackson`.

RabbitMQ eviction additionally requires `spring-boot-starter-rabbitmq`, a `ConnectionFactory` with
publisher confirms and returns enabled, and the Rabbit properties below. `AUTO` selects Rabbit only
when those Rabbit cache properties and a connection factory are present; otherwise it uses the Redis
reliable topic transport.

## Configuration

```yaml
megalith:
  cache:
    local:
      initial-capacity: 512
      maximum-entries: 12400
      ttl-jitter: 0.1
    single-flight:
      wait-timeout: 5s
      lock-entry-ttl: 30m
    eviction:
      transport: AUTO # AUTO, RABBIT, or REDIS
      rabbit:
        queue-prefix: cache.auth.evict.queue.
        exchange: cache.auth.evict.fanout.exchange
        confirm-timeout: 5s
      redis:
        topic: megalith.cache.evict
```

Rabbit queues are exclusive, auto-delete queues created per replica. The exchange is durable.
Rabbit reconnection clears the entire local cache because messages may have been missed while the
replica was disconnected.

## Failure Semantics

| Operation | Behavior |
| --- | --- |
| Redis L2 read or lock unavailable | Run the source method and populate only L1 |
| Tracked cache registry, L2 read, or lock unavailable | Run the source method without caching |
| Local or remote load lock timeout | Run the source method without caching |
| Cached value cannot be decoded | Delete it best-effort and reload from the source |
| Source returns `null` | Return `null`; do not write L1 or L2 |
| Cache serialization or L2 write fails | Return the source result and record a failure metric |
| Eviction lock, Redis delete, or broadcast fails | Throw; eviction is fail-closed |

Multi-key eviction sorts and acquires all distributed locks before deleting any key. It keeps those
locks through exact Redis deletion, local invalidation, and confirmed broadcast, then releases them
in reverse order.

Micrometer meters are emitted when a `MeterRegistry` is available:

- `megalith.cache.requests` with `result=l1_hit|l2_hit|source`
- `megalith.cache.failures` with an `operation` tag
- `megalith.cache.lock.timeouts` with a `scope` tag
- `megalith.cache.evictions` with `transport` and `result` tags

## Contract upgrades

Increase the annotation version and update the shared descriptor when changing cached arguments
or payloads incompatibly. Deploy cached reads and eviction consumers together so they use the same
contract. Auth owns four authorization and navigation contracts. Exhibit caches immutable published content by
article and revision for five minutes. Their Rust services use the repository-local `cache-rs` crate
and carry the same descriptors, key format, and eviction protocol. Rust methods use
`#[cache_rs::cache(CONTRACT)]` on an async method returning `anyhow::Result<Option<T>>`.
The macro reads through `self.cache`, using every method argument in declaration order to form
the typed key. The shared `Contract` supplies the namespace, version, TTL and key tracking for
both reads and eviction. Errors and absent values leave the cache empty. Fresh authorization reads
call the source directly. See the [attribute definition](../../rust/cache-rs/macros-rs/src/lib.rs),
[auth methods](../../../micro-auth-rs/src/adapter/outbound/directory.rs), and
[exhibit method](../../../micro-exhibit-rs/src/adapter/outbound/directory.rs).

For tracked-cache upgrades that change registry semantics, stop replicas using the affected
contracts and let their maximum L1/L2 TTL expire before starting incompatible replicas. Retire old
registry keys only after no cached value can outlive them. Preserve unrelated Redis data, including
tokens, visit counters, and collaboration state.

## Verification

```bash
./gradlew :cache-java:check
./gradlew :cache-java:integrationTest
```

The integration suite uses Testcontainers to verify single-flight, TTL, load/eviction ordering,
Redis reliable-topic invalidation and confirmed RabbitMQ fanout across two local-cache replicas.

For the opt-in test against already-running local middleware, including latency distributions,
single-flight, TTL, load-versus-eviction ordering, cleanup, and interpretation, see
[BENCHMARK.md](BENCHMARK.md).
