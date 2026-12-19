import { mkdir, unlink } from 'node:fs/promises'
import path from 'node:path'
import { fileURLToPath } from 'node:url'

const root = path.resolve(fileURLToPath(new URL('..', import.meta.url)))
const clientRoot = path.join(root, 'dist/client')
const binaryRoot = path.join(root, 'dist/bin')
const binaryPath = path.join(binaryRoot, 'megalith-frontend')
const generatedEntry = path.join(root, 'dist/standalone-entry.ts')
const publicAssetsPath = path.join(clientRoot, '.vite/public-assets.json')

const inlineForwardedParsePlugin: Bun.BunPlugin = {
  name: 'inline-otel-forwarded-parse',
  setup(build) {
    build.onLoad(
      { filter: /@opentelemetry[\\/]instrumentation-http[\\/]dist[\\/]utils\.mjs$/ },
      async ({ path: modulePath }) => {
        const source = await Bun.file(modulePath).text()
        return {
          contents: source.replace(
            'const forwardedParse = __require("forwarded-parse");',
            'import forwardedParse from "forwarded-parse";'
          ),
          loader: 'js'
        }
      }
    )
  }
}

const browserOnlyPackages = ['dompurify', 'happy-dom', 'isomorphic-dompurify', 'jsdom']

const files: string[] = []
const glob = new Bun.Glob('**/*')
for await (const file of glob.scan({ cwd: clientRoot, dot: true, onlyFiles: true })) {
  files.push(file.replaceAll(path.sep, '/'))
}

const publicAssets = Object.fromEntries(
  files
    .filter((file) => file !== 'index.html' && !file.startsWith('.vite/'))
    .sort()
    .map((file) => [`/${file}`, file])
)

await mkdir(path.dirname(publicAssetsPath), { recursive: true })
await mkdir(binaryRoot, { recursive: true })
await Bun.write(publicAssetsPath, `${JSON.stringify(publicAssets, null, 2)}\n`)
await Bun.write(
  generatedEntry,
  `await import('../server/telemetry.ts')
const [{ startProductionServer }, { render }] = await Promise.all([
  import('../server/production.ts'),
  import('./server/entry-server.js')
])
// AOT keeps each module's directory. Assets are relative to this entry, not server/production.ts.
await startProductionServer(render, import.meta.dir + '/client')
`
)

try {
  const result = await Bun.build({
    entrypoints: [generatedEntry],
    target: 'bun',
    format: 'esm',
    metafile: true,
    minify: { syntax: true, whitespace: true, identifiers: false },
    plugins: [inlineForwardedParsePlugin],
    // Without an explicit production define the standalone bundle picks up Vue's development
    // build, whose error handler rethrows. That turned a failed prefetch into an unhandled
    // rejection and terminated the whole SSR process.
    define: { 'process.env.NODE_ENV': '"production"' },
    compile: {
      aot: true,
      outfile: binaryPath,
      assets: [clientRoot]
    }
  })

  if (!result.success) {
    for (const log of result.logs) console.error(log)
    process.exitCode = 1
  } else {
    if (!result.metafile) throw new Error('Missing standalone build metadata')
    const inputs = Object.keys(result.metafile.inputs).map(
      (file) => `/${file.replaceAll(path.sep, '/')}`
    )
    for (const packageName of browserOnlyPackages) {
      if (inputs.some((file) => file.includes(`/node_modules/${packageName}/`))) {
        throw new Error(`${packageName} must not be included in the standalone server`)
      }
    }
    console.log(`Standalone executable created at ${path.relative(root, binaryPath)}`)
  }
} finally {
  await unlink(generatedEntry).catch(() => undefined)
}
