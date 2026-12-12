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
Root build inputs select all images for the affected ecosystem. An unavailable Git base selects all
checks and images. Manual dispatch uses the explicitly requested services.

Python 3.9+ is required on the Actions runner and the SSH deployment host. The
deployment preparation step passes the standalone Python source through the
existing SSH action, so the host needs no checkout or third-party Python packages.
The application container images do not need Python.

## Production deployment

The runner installs `wireguard-tools` and passes the `WIREGUARD_CONFIG` secret to `wg-quick`.
The WireGuard endpoint is distinct from `HOST:PORT`, the SSH destination inside the tunnel.
Use `USERNAME` and `DEPLOY_SSH_KEY` for SSH and set `DEPLOY_SSH_FINGERPRINT` to the trusted
SHA256 **server host key** fingerprint. The runner does not rewrite addresses or use wstunnel.

The SSH action changes to `/root/megalith/apps` before running Compose. Provision the following
on the host, not in Git:

- `docker-compose.yml` for the frontend and five backend services, and
  `docker-compose.infrastructure.yml` for `micro-gateway-rs` only.
- The deployment `.env` with `MEGALITH_INFRA_HOST` set to the infrastructure peer's private
  address, plus the files referenced by `env_file`. Do not log rendered Compose credentials.
- A shared Docker network for the applications, gateway and independently managed nginx.
  Deployments use `--no-deps`; they do not start services on the infrastructure peer.

Workflow inputs and credentials are passed through environment variables. Build
tools run as argument lists, and any failed command stops its step. Deployments
remain sequential, wait for container health, and remove temporary Compose
overrides even when a deployment fails.

Rust image tags follow the module directory, not the Compose DNS name. For example dispatch
`micro-search` to build `mingchiuli/megalith-micro-search-rs:latest`. Keep `micro-auth`,
`micro-exhibit` and `micro-search` as the service names in Compose and application URLs.

## Search maintenance

Stage `scripts/sync_search.py` on the VPS as `megalith-ops/sync_search.py` beside the Compose
files. Run it without flags first. It reads the rendered `micro-search` environment, queries
RabbitMQ's management HTTP API over WireGuard on port `15672` and checks all ten search queues.
Use a monitoring account with access to the configured vhost via `RABBITMQ_MONITOR_USER`
and `RABBITMQ_MONITOR_PASSWORD` in the process environment. Otherwise the script uses the
application's RabbitMQ credentials, which must have management read access. Missing counters,
authentication errors or unreachable queues stop the procedure; do not assume empty queues.

Only set `megalith-ops/search-cutover.pending` for an intentional maintenance window.
On `micro-search` deployment the synchronizer checks the remote OpenObserve `/healthz`
before stopping writes, then starts only local application containers. It drains events and
checks the three indexes before resuming consumers and writers. A failed run leaves the marker
in place; inspect the maintenance state and index swap before retrying.

## Router cutover checklist

Keep router Compose files, HAProxy configuration and peer addresses outside this repository.

- [ ] Check WireGuard routing from the application containers. If switching the router to WSS,
  verify a fresh handshake and bidirectional traffic before retiring the direct path.
- [ ] Configure dnsmasq so only VPN clients resolve the monitoring hostname to the **application
  host's** tunnel address. Check HTTPS access through nginx and denial outside the VPN.
- [ ] Configure HAProxy on the router for MariaDB (`3306`), Redis (`6379`), RabbitMQ (`5672`),
  Meilisearch (`7700`) and OpenObserve (`5080`). Limit access to the application peer and verify
  LAN/WAN isolation. Restrict management traffic (`15672`) to GET requests for the search queues.
- [ ] From the application network, verify authenticated connections, the expected database and
  gateway route targets, search indexes and telemetry delivery. Roll out services in stages and
  check VPS memory, swap and request latency before increasing load.

## Pull request checks

Pull requests use their base/head merge base for change selection, falling back to all services when
commits are unavailable. PRs run quality checks only; image publication and deployment jobs reject
PR events. Java quality checks include base and cache integration tests. The base contract check runs the Rust
`BaseClient` against the real base application and an isolated database in read-only maintenance mode.
Run it locally with `python3 -m scripts.checks base-contract` using Docker, Rust and the Java toolchain.
Rust quality also starts the search binary against Redis, RabbitMQ and Meilisearch and tests its HTTP and message contracts.
Frontend quality runs the full `frontend:check`, including SSR builds and smoke tests. Workflow
selection/guard tests run through `python3 -m unittest discover -s scripts/tests`.
