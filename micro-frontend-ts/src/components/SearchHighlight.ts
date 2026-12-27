import { Parser } from 'htmlparser2'
import { defineComponent, h } from 'vue'

const emphasis = new Set(['b', 'em', 'i', 'mark', 'strong'])
const ignored = new Set(['script', 'style', 'textarea', 'option'])

// Meilisearch returns marked-up strings. Only construct text and fixed emphasis
// nodes: never copy through attributes or inject the response as HTML.
export default defineComponent({
  props: { text: { type: String, required: true } },
  setup(props) {
    return () => {
      const parts: Array<string | ReturnType<typeof h>> = []
      const tags: string[] = []
      let hidden = 0
      const parser = new Parser({
        onopentag(name) {
          if (ignored.has(name)) hidden++
          if (emphasis.has(name)) tags.push(name)
        },
        onclosetag(name) {
          if (ignored.has(name)) hidden--
          if (emphasis.has(name)) tags.pop()
        },
        ontext(text) {
          if (hidden) return
          const tag = tags.at(-1)
          parts.push(tag ? h(tag, text) : text)
        }
      })
      parser.end(props.text)
      return h('span', parts)
    }
  }
})
