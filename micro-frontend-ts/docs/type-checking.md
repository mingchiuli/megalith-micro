# Frontend type checking

Bun 1.5.0 supplies `bun check` and `bun fmt` (using `.oxfmtrc.json`). The root `packageManager`
pins Bun; the frontend package and root lockfile pin the Vize mapper. Keep `tsrs` installed
for Oxlint's type-aware backend, not as a second type-check step.

## Projects and commands

| Project                | Inputs                                                               | Checker               |
| ---------------------- | -------------------------------------------------------------------- | --------------------- |
| `tsconfig.app.json`    | App TypeScript, Vue scripts/templates, generated global declarations | `bun check` with Vize |
| `tsconfig.vitest.json` | App sources, tests, server helpers, generated global declarations    | `bun check` with Vize |
| `tsconfig.bun.json`    | Vite config, Bun server, build and smoke scripts                     | `bun check`           |

From the repository root:

```bash
bun install --frozen-lockfile
bun run --filter megalith-frontend-ts lint
bun run --filter megalith-frontend-ts test:lint
bun run --filter megalith-frontend-ts type-check
bun run --filter megalith-frontend-ts test:type-check
bun run frontend:check
bun run frontend:build
```

`frontend:check` runs the frontend's `verify` script: lint, formatting, type checks, type-check
and lint smoke tests, unit-test coverage, client/SSR builds, standalone packaging, and SSR/OTel
smoke tests. `quality:ci` runs formatting, type checks, smoke tests for the checker and lint backend,
and unit-test coverage. The Docker build runs `build`, which performs type checks and builds the
standalone executable. Vite compiles the client and SSR bundles; Bun packages the executable.
Neither the checker nor the mapper is needed in the production image.

## Vue content mapper

The app and Vitest configs register `vize` for `.vue` files through `contentMappers`.
`--runExternalCode` permits the compiler to start this mapper. Vize supplies virtual TypeScript
and source mappings so diagnostics point at the authored Vue file. Keep the generated
`auto-imports.d.ts` and `components.d.ts` in each project's inputs for auto-imported bindings.
Do not restore a wildcard `declare module '*.vue'` fallback: component imports must retain
their actual props and emits rather than a generic component type.

Run the compiler through `bun --bun check`, including for manual checks:

```bash
cd micro-frontend-ts
bun --bun check --runExternalCode --noEmit -p tsconfig.app.json --composite false
```

`--bun` also makes the mapper's Node entrypoint run under Bun, so the build image does not
need a Node installation. Keep `--noEmit` and `--composite false` on these checks to avoid
emitting JavaScript, declarations, or build metadata into the source tree.

## Type-aware linting

Bun 1.5.0's `bun lint --no-script --doctor` reports all 30 configured Vue rules as unsupported.
Do not silence these diagnostics with `--allow-unsupported`. `lint` runs the lockfile-installed Oxlint with warnings denied, both locally and in CI.
The workflow does not download a separate Action-selected Oxlint version.
The `OXLINT_TSGOLINT_PATH` environment variable selects `scripts/tsrs-lint.ts`, which launches
the workspace `tsrs-lint` backend under Bun and enables external content mappers. This opt-in
is required even when linting TypeScript that belongs to a project with Vue content mappers.
No separate Go-based `oxlint-tsgolint` package is needed.

The shared Oxlint config enables `typescript/no-floating-promises`,
`typescript/no-misused-promises`, and `typescript/await-thenable` as errors.
The `test:lint` smoke test checks valid and invalid TypeScript under the app, Vitest, and Bun
project settings, and asserts each rule is actually enforced. It runs in `quality:ci`.

Oxlint currently does not send `.vue` scripts to its type-aware backend. Vue files retain
their existing syntax lint rules and the separate `bun check`/Vize script and template type checks;
these do not enforce the three type-aware lint rules inside Vue files. Do not remove the
separate type-check step or claim Vue type-aware lint coverage based on a successful lint run.
Use `bun run lint` rather than invoking Oxlint directly so the Rust backend is always selected.
Editor integrations need the same `OXLINT_TSGOLINT_PATH` setting (an absolute path is safest).

## Upgrading and editor support

Upgrade Bun and Vize separately and compare diagnostics after each change.

`test:type-check` checks valid fixtures and deliberately invalid Vue scripts, templates, props,
emits, TypeScript component consumers, and Bun sources. It extends the actual project configs,
asserts diagnostic codes and original filenames, and removes its temporary files afterward.
CI runs it alongside type checks and the existing tests. After upgrades, run the full frontend
check and build as well; do not suppress mapper failures or weaken strictness to obtain a pass.

CLI migration does not automatically replace an IDE's language service. For an editor with
content-mapper support, use the workspace `tsrs --lsp` and enable external mapper execution
according to the editor integration. JetBrains users should keep Vue support enabled; do not
point its legacy TypeScript SDK field at `tsrs` and assume it implements the old JS compiler API.

References: [tsrs usage](https://github.com/oxc-project/tsrs/blob/main/docs/USAGE.md),
[tsrs editor setup](https://github.com/oxc-project/tsrs/blob/main/docs/LSP.md),
[Vize content mapper](https://vizejs.dev/guide/content-mapper/index.html).
