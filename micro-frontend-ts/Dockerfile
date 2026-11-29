FROM oven/bun:1.4.5 AS build

WORKDIR /app
COPY package.json bun.lock ./
COPY micro-frontend-ts/package.json micro-frontend-ts/package.json
RUN bun install --frozen-lockfile --filter megalith-frontend-ts

COPY micro-frontend-ts micro-frontend-ts
WORKDIR /app/micro-frontend-ts
RUN bun run build

FROM debian:bookworm-slim AS runtime

ARG DEBIAN_FRONTEND=noninteractive
ENV NODE_ENV=production \
    PORT=1919

RUN apt-get update \
    && apt-get install --yes --no-install-recommends ca-certificates curl tzdata \
    && rm -rf /var/lib/apt/lists/* \
    && groupadd --system megalith \
    && useradd --system --gid megalith --home-dir /app --no-create-home megalith

WORKDIR /app
COPY --from=build --chown=megalith:megalith --chmod=0755 \
  /app/micro-frontend-ts/dist/bin/megalith-frontend /app/megalith-frontend

USER megalith
EXPOSE 1919
STOPSIGNAL SIGTERM

CMD ["/app/megalith-frontend"]
