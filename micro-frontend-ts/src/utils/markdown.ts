import { config } from 'md-editor-v3'
import 'md-editor-v3/lib/preview.css'
import katexJs from 'katex/dist/katex.min.js?url'
import katexCss from 'katex/dist/katex.min.css?url'
import mermaidJs from 'mermaid/dist/mermaid.min.js?url'
import echartsJs from 'echarts/dist/echarts.min?url'

// Only pass URLs to the editor: its optional engines are classic scripts,
// not eager module imports in the browser or the SSR executable.
config({
  // The sanitizer strips MathML. Do not leave a second copy of its text.
  katexConfig: (options) => ({ ...options, output: 'html', trust: false }),
  editorExtensions: {
    katex: { js: katexJs, css: katexCss },
    mermaid: { js: mermaidJs },
    echarts: { js: echartsJs }
  }
})

export const previewFeatures = (source: string) => ({
  noHighlight: !/```|~~~|^(?: {4}|\t)/m.test(source),
  noKatex: !/\\[[(]|\$[^$]*\$/.test(source),
  noMermaid: !/(?:`{3,}|~{3,})\s*mermaid\b/.test(source),
  noEcharts: !/(?:`{3,}|~{3,})\s*echarts\b/.test(source)
})
