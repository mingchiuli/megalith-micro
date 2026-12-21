# GitHub Actions scripts

The workflows keep job dependencies, matrices, actions, and secrets in YAML. All
`run` steps call these Python entry points, which use only the standard library:

Run them as modules from the repository root, for example:

```bash
python3 -m scripts.checks java
```

Both workflows use the repository root as the working directory for `run` steps.
Relative imports need no editor-specific configuration.

| Script | Responsibility |
| --- | --- |
| `checks.py` | Java, Rust, frontend quality checks, and Java image builds |
| `services.py` | Changed-service selection and GitHub job outputs |
| `cache_release.py` | Cache/native-hints release tags, Maven Central version checks, joint publication, and finalization |
| `wireguard.py` | Temporary runner VPN setup and cleanup |
| `deploy.py` | Compose deployment, health checks, image cleanup, and nginx reload |
| `sync_search.py` | Inspect the live BLOG outbox and search queues, or rebuild all three Meilisearch projections during a maintenance window |

The selector reports quality checks separately from image builds. A Rust library change checks
the workspace and selects its consumers through Cargo's local production and build dependencies.
Changes to the Java cache starter and architecture tests run checks without publishing base.
Changes in dedicated test directories run the corresponding checks. Workflow and script changes run all checks.
Changes to `scripts/deploy.py` select all seven applications because the script owns their shared
Compose deployment contract. Other tooling changes alone do not publish images.
Root build inputs select all images for the affected ecosystem. An unavailable Git base selects all
checks and images. Manual dispatch uses the explicitly requested services.

Python 3.9+ is required on the Actions runner and the SSH deployment host. The
deployment preparation step passes the standalone Python source through the
existing SSH action, so the host needs no checkout or third-party Python packages.
The application container images do not need Python.

## Production deployment

The first release with the service directory requires the
[Base and service migrations](../docs/migration/cutover.md#maintenance-window) and exact Auth
cache invalidation before reopening traffic. The deployment workflow does not run these SQL
scripts. Do not roll out the new Base and authority editor against the legacy route schema.

The runner installs `wireguard-tools` and passes the `WIREGUARD_CONFIG` secret to `wg-quick`.
The WireGuard endpoint is distinct from `HOST:PORT`, the SSH destination inside the tunnel.
Use `USERNAME` and `DEPLOY_SSH_KEY` for SSH and set `DEPLOY_SSH_FINGERPRINT` to the trusted
SHA256 **server host key** fingerprint. The runner does not rewrite addresses or use wstunnel.

The SSH action changes to `/root/megalith/apps` before running Compose. Provision the following
on the host, not in Git:

- `docker-compose.yml` for the frontend and five backend services, and
  `docker-compose.infrastructure.yml` for `micro-gateway-rs`, `redis` and `rabbitmq`. Both files share
  the same project. Target services by name and never use `--remove-orphans`.
- The deployment `.env` with `MEGALITH_DNS` set to the application bridge's private resolver
  address, plus the files referenced by `env_file`. Do not log rendered Compose credentials.
- A shared Docker network for the applications, gateway and independently managed nginx.
  Deployments use `--no-deps`; they do not start services on the infrastructure peer.

Compose owns the service URLs, including `SSR_API_BASE_URL` and `MEGALITH_BLOG_SYNC_URL`.
The CI override selects the image and, for the frontend, sets `OTEL_SERVICE_VERSION` only.
Docker resolves the `svc.chiu.wiki` aliases on the shared network. Explicitly set the services'
`dns` to the private resolver for `infra.chiu.wiki`; a host loopback address is not a container
DNS server. The host must resolve these names too, since maintenance runs outside Docker.

The application host runs `megalith-dns.service` with `/etc/megalith-dns/dnsmasq.conf` and
`guard.nft`. Keep the listener and input rules aligned with the WireGuard and bridge interfaces
if the network is recreated. Test a known infrastructure record from a container, a public name,
and a missing internal name (NXDOMAIN). Do not forward unresolved private zones to public DNS.

Workflow inputs and credentials are passed through environment variables. Build
tools run as argument lists, and any failed command stops its step. Deployments
remain sequential, wait for container health, and remove temporary Compose
overrides even when a deployment fails.

Rust service keys match their module directories. For example dispatch `micro-search-rs`
to build `mingchiuli/megalith-micro-search-rs:latest`. Use the `*.svc.chiu.wiki` aliases
in application URLs, not the service keys. On existing hosts, back up Compose, rename
the Auth, Exhibit and Search keys, and replace each old container before starting its
successor. Never run both consumers against the same queue during the cutover.
Stage the matching `sync_search.py` before the first deployment with the new keys.

## VPS memory checks

After moving RabbitMQ to the 1 vCPU VPS, keep host swap enabled and review memory over
24–72 hours before moving another service. Sample during publishing, cache invalidation,
index updates and deployments, not just while idle. Allow for the temporary CLI container
used by [search maintenance](#search-maintenance).

**Baseline (2026-12-21 03:41 UTC).** About 19 minutes after the broker restart, the host had
323 MiB available out of 929 MiB RAM and used 305 of 511 MiB swap. A five-second sample
showed no swap-out. This is a snapshot, not a capacity guarantee.

| Container | RAM incl. cache (MiB) | Swap (MiB) | Peak RAM / limit (MiB) | `max` / `oom_kill` events |
| --- | ---: | ---: | ---: | ---: |
| RabbitMQ | 37.9 | 68.4 | 227.6 / 256 | 0 / 0 |
| Base | 159.6 | 91.6 | 256 / 256 | 520 / 0 |

Run from the VPS deployment directory. The cgroup v2 memory and swap sizes are in bytes.
Record the container ID alongside `memory.peak` and event counters: recreating a container
resets these readings.

```sh
free -m
vmstat 1 6
cat /proc/pressure/memory
check_memory() (
  set -eu
  id=$(docker compose -f "$1" ps -q "$2")
  docker inspect -f '{{.Name}} {{.Id}}' "$id"
  pid=$(docker inspect -f '{{.State.Pid}}' "$id")
  cg=$(awk -F: '$1 == "0" {print $3}' "/proc/$pid/cgroup")
  cd "/sys/fs/cgroup${cg:?Missing cgroup v2 path}"
  grep -H . memory.current memory.peak memory.max memory.swap.current memory.swap.max \
    memory.events memory.pressure
)
check_memory docker-compose.yml micro-base
check_memory docker-compose.infrastructure.yml rabbitmq
```

- Use `available` rather than `free`. Ignore the first `vmstat` row (averages since boot).
  Sustained `si`/`so` activity with rising memory pressure indicates contention; occupied
  swap alone does not. Do not flush swap just to lower the number.
- Compare **changes** in `memory.events`. `max` counts attempts to exceed the RAM limit,
  not process kills. Check Base first if it keeps rising. Investigate any new `oom_kill`,
  sustained stalls or broker alarms before reducing limits or adding workloads.

## Search maintenance

Stage `scripts/sync_search.py` on the VPS as `megalith-ops/sync_search.py` beside the Compose
files. Run it without flags first. It reads the rendered `micro-search-rs` environment and
checks that the configured AMQP address belongs to the local `rabbitmq` service in the
adjacent `docker-compose.infrastructure.yml`. It runs `rabbitmqctl list_queues` in a temporary
128 MiB container using the broker's exact local image, network namespace and read-only
mounts. This keeps the CLI outside the broker's memory limit. No HTTP API, host mapping or
monitor credentials are needed.

Check all ten search queues in the configured vhost. `messages` includes ready and
unacknowledged deliveries. A missing queue, invalid counters or a failed CLI command stops
maintenance; never assume the queue is empty.

Only set `megalith-ops/search-cutover.pending` for an intentional maintenance window.
On `micro-search-rs` deployment the synchronizer checks the remote OpenObserve `/healthz`
before stopping writes, then starts only local application containers. It drains events and
checks the three indexes before resuming consumers and writers. A failed run leaves the marker
in place; inspect the maintenance state and index swap before retrying.

## Router cutover checklist

Keep Compose files, nginx configuration, DNS provider credentials, certificates and WireGuard
profiles on their respective hosts. These are deployment checks, not CI provisioning steps.

**VPS Redis**

- Provision Redis 8 before starting Base, Auth, Exhibit, Search and Sync. Use the Docker
  alias `redis.svc.chiu.wiki:6379` without host port mappings or a router DNS record.
  Keep the authenticated `redis/redis.conf` read-only and separate from `redis/data`.
- The container limit is 96 MiB; Redis uses 32 MiB with `noeviction`. Monitor memory,
  rejected writes and persistence errors. Keep RDB snapshots and AOF with `everysec`.
- For an RDB-only import, stop writers, verify the snapshot checksum and load it in an
  isolated instance with AOF off. Enable AOF at runtime, wait for a successful rewrite,
  then verify an AOF restart and key counts before reconnecting clients. Once writes resume,
  a rollback must transfer the latest state, not just restore the pre-cutover snapshot.

**VPS RabbitMQ**

- Provision `rabbitmq` before Base, Auth, Exhibit and Search. Set `spring.rabbitmq.host` to
  `mq.svc.chiu.wiki` and use port `5672`. Do not publish broker ports with Docker. Persist
  `/var/lib/rabbitmq` in `rabbitmq/data` and retain the node name when restoring it.
- Set Docker memory and memory-plus-swap to `256m` each. After recreation verify cgroup v2
  `memory.max` is `268435456` and `memory.swap.max` is `0` inside the broker container.
  If Docker reports the limits but the kernel still allows swap, reapply them with
  `docker update --memory 256m --memory-swap 256m CONTAINER_ID` and recheck. Existing
  swapped pages can remain until accessed. Keep the absolute RabbitMQ memory watermark
  at `160MiB` and the disk free limit at `2GB`.
  Monitor broker alarms, ready and unacknowledged messages, cgroup `memory.events` and
  host swap pressure. Publisher throttling does not prevent an OOM kill.
- Use `rabbitmq:4.3.4` with `rabbit@localhost` and a read-only `/etc/rabbitmq/enabled_plugins`
  containing `[].` to disable optional plugins, including the image's default Prometheus plugin.
  Check the AMQP listener for health. Do not rely on an HTTP port or run a second Erlang VM
  inside the broker container for routine probes.
- For a broker move, pause publishers, drain queues, then stop clients and recheck all outbox
  rows, ready and unacknowledged counts, retries and dead letters. Definitions contain no
  messages. Compare durable queues, exchanges and bindings before starting clients. Verify
  the two exclusive cache queues reappear and check consumer counts and search maintenance.
  Retain the stopped source and its data. After writes resume, drain or transfer outstanding
  deliveries before reverting: confirmed events may no longer exist in the outbox.

**Application tunnel**

- Verify a fresh WireGuard handshake through the WSS client and bidirectional traffic. The
  router watchdog checks reachability and handshake age before a rate-limited WSS client
  restart. Do not restart databases or the operator tunnel in response to a failed probe.
- Use nginx stream for MariaDB (`3306`) and HTTP for Meilisearch (`7700`) and OpenObserve
  (`5080`). Only the application peer should reach these listeners. Keep AMQP on the VPS.
- Verify credentials from the application network, database route targets, search indexes and
  telemetry ingestion before rollout. A ping or a successful Compose parse is not sufficient.
- For `micro-base`, use the three Spring `MANAGEMENT_*_HEADERS_AUTHORIZATION` settings
  without `OTEL_EXPORTER_OTLP_HEADERS`. If a shared `env_file` supplies both, unset the
  generic header for Base only. Duplicate Authorization headers cause nginx to reject OTLP
  with HTTP 400. Leave the generic header available to clients that depend on it.
- Auth, exhibit and search declare their Redis response timeouts in `application.yml`
  (`spring.data.redis.timeout`): auth and exhibit `2s`, search `3s`. Override with
  `SPRING_DATA_REDIS_TIMEOUT` (`3s` or milliseconds). Size this client timeout for a
  full local batch transfer, not just the round-trip time.
  Test with a cold recommendation page and a second cursor page; a small PING does not
  exercise snapshot writes. The gateway allows 5s for the single authorization request
  (`megalith.blog.auth.timeout_ms` in its `application.yml`, `MEGALITH__BLOG__AUTH__TIMEOUT_MS`
  to override).

**Direct administration**

- Point the DDNS A record at the PPPoE WAN address, not a proxy's egress IP. Verify that the
  DNS provider authorizes the actual API egress, and that DNS checks do not return synthetic
  addresses. Publish only the home WireGuard UDP listener on the WAN.
- Use a dedicated operator peer and route only the home tunnel address to it. The public
  endpoint must resolve before connection. During a session the home dnsmasq can serve as
  the client's resolver: it answers management names and forwards other queries to WAN DNS.
- Use ACME DNS-01 for the management certificate. Verify the chain, all nginx hostnames and the
  key pair before reloading nginx. Check the served certificate after reload. Keep the HTTPS
  listener closed to application traffic until a trusted certificate is available.
- Publish nginx `9443` only on the router's LAN and management tunnel addresses. Match each
  ingress interface and source before Docker DNAT and restrict forwarding to the published port.
  Preserve the LAN and management peer allowlists in both active and renewal configurations.
- Test the four management names from a LAN client with WireGuard off and again over `wg_home`.
  Confirm they resolve to the corresponding router address, not Fake-IP, while `home.chiu.wiki`
  still resolves publicly. Verify OpenObserve, Zashboard and AdGuard Home on `9443`
  from both paths, and verify denial from the WAN and the application peer.
  For Zashboard, check authenticated API calls and
  live WebSocket updates, and confirm the operator peer cannot reach `9090` directly.
  For AdGuard Home, check that the LuCI link opens the login page, anonymous `/control/status`
  returns `401`, and LAN DNS still blocks advertising domains while resolving normal sites.
  The APK virtual package records the manually installed core version for LuCI dependencies;
  update it alongside the binary. Recheck the local dashboard link after LuCI plugin upgrades.
  Test LuCI separately on the router's LAN address from the home LAN (`80`
  and `443`) and on the operator tunnel address (`443`). Verify denial from the WAN and the
  application peer. Keep a tested LAN SSH recovery path when changing tunnel or firewall rules.
- Check the authoritative DDNS record separately from local DNS caches and the active client
  profile. Editing an exported WireGuard file does not change a previously imported tunnel.

### macOS split DNS

Bind the management names to the WireGuard **network service**, not a permanent
`/etc/resolver/home.chiu.wiki` file. A fixed resolver stays active even when the tunnel
is down. Do not send the entire `home.chiu.wiki` suffix to the VPN: the public endpoint
must resolve before WireGuard can connect.

1. Run `scutil --nc list` and find the UUID next to `chiu-home`. Obtain the router's
   tunnel DNS address from the operator configuration. Confirm the tunnel routes that
   address and the WireGuard profile does not override global DNS.
2. Run `sudo scutil --prefs`. Replace `SERVICE_UUID` below with that Mac's UUID:

   ```text
   get /NetworkServices/SERVICE_UUID/DNS
   d.show
   ```

   Record the original dictionary locally. The following example assumes it contains
   only `__INACTIVE__ : TRUE`. If the path is missing or already has custom settings,
   stop and review them: `set` replaces the entire DNS dictionary.
3. In the same session, substitute the actual tunnel resolver for `TUNNEL_DNS` and
   the same UUID for `SERVICE_UUID`. The `*` marks an array and `#` a number.

   ```text
   d.init
   d.add ServerAddresses * TUNNEL_DNS
   d.add SupplementalMatchDomains * luci.home.chiu.wiki clash.home.chiu.wiki adguard.home.chiu.wiki monitor.home.chiu.wiki
   d.add SupplementalMatchDomainsNoSearch # 1
   d.show
   set /NetworkServices/SERVICE_UUID/DNS
   commit
   apply
   quit
   ```

4. If a legacy `/etc/resolver/home.chiu.wiki` file points at the tunnel, move it
   **outside** `/etc/resolver/` for rollback. Leave unrelated resolver files alone.

**Verify** with the tunnel on, then off on the home LAN. Use the macOS resolver rather
than `dig` or `nslookup`, which can bypass the system's split DNS selection.

```sh
scutil --dns
for name in luci clash adguard monitor; do
  dscacheutil -q host -a name "$name.home.chiu.wiki"
done
dscacheutil -q host -a name home.chiu.wiki
```

With WireGuard on, expect four supplemental resolvers and the router's tunnel address.
With it off, those resolvers should disappear and the four names should return the LAN
address at home. The public endpoint must resolve publicly in both cases. Recheck the UUID
and settings after reimporting or editing the profile; a replacement service may have a new UUID.

**Roll back** in `sudo scutil --prefs` by restoring the recorded dictionary. For the
original inactive-only configuration, use:

```text
d.init
d.add __INACTIVE__ ? true
set /NetworkServices/SERVICE_UUID/DNS
commit
apply
quit
```

Restore the old resolver file only if intentionally returning to fixed DNS. If results
are stale, run `dscacheutil -flushcache` and repeat the checks.

## Pull request checks

Pull requests use their base/head merge base for change selection, falling back to all services when
commits are unavailable. PRs run quality checks only; image publication and deployment jobs reject
PR events. Java quality checks include base and cache integration tests. The base contract check runs the Rust
`BaseClient` against the real Base application in blog maintenance mode and checks that a
Rust login notification reaches MariaDB via an isolated RabbitMQ broker.
Run it locally with `python3 -m scripts.checks base-contract` using Docker, Rust and the Java toolchain.
Rust quality also starts the search binary against Redis, RabbitMQ and Meilisearch and tests its HTTP and message contracts.
Frontend quality runs the full `frontend:check`, including SSR builds and smoke tests. Workflow
selection/guard tests run through `python3 -m unittest discover -s scripts/tests`.
