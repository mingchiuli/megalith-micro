import { describe, expect, it } from 'vitest'
import { mount } from '@vue/test-utils'
import SearchHighlight from '@/components/SearchHighlight'
import { sanitizeHtml } from '../sanitize'

describe('universal HTML sanitizer', () => {
  it('preserves the safe markup used by rendered markdown', () => {
    const clean = sanitizeHtml(
      '<h2 id="intro">Intro</h2><pre><code class="language-ts" data-line="1">code</code></pre>' +
        '<a href="https://example.com" target="_blank" rel="noopener">link</a>' +
        '<img src="https://example.com/image.png" alt="preview" loading="lazy">'
    )

    expect(clean).toContain('<h2 id="intro">Intro</h2>')
    expect(clean).toContain('class="language-ts"')
    expect(clean).toContain('data-line="1"')
    expect(clean).toContain('target="_blank"')
    expect(clean).toContain('loading="lazy"')
  })

  it('keeps open only on details, without inline handlers', () => {
    const clean = sanitizeHtml(
      '<details open ontoggle="bad()"><summary open>Code</summary></details>'
    )
    expect(clean).toMatch(/<details open[^>]*><summary>Code/)
    expect(clean).not.toContain('ontoggle')
  })

  it('keeps numeric math metrics but drops unrelated styles and URLs', () => {
    const clean = sanitizeHtml(
      '<span style="top:-3.2em;height:1em;position:fixed;background:url(https://example.test);margin-left:var(--x)">x</span>'
    )
    expect(clean).toContain('top:-3.2em')
    expect(clean).toContain('height:1em')
    expect(clean).not.toMatch(/fixed|url|var|example/)
  })

  it('removes executable and untrusted markup', () => {
    const clean = sanitizeHtml(
      '<script>alert(1)</script><style>body{display:none}</style>' +
        '<iframe src="https://example.com"></iframe><p onclick="alert(1)" style="color:red" data-secret="x">' +
        '<a href="javascript:alert(1)">unsafe</a><img src="x" onerror="alert(1)">safe</p>'
    )

    expect(clean).not.toMatch(/script|style|iframe|onclick|onerror|javascript:|data-secret/i)
    expect(clean).toContain('safe')
  })

  it('preserves surrounding text and restricts highlights to inline emphasis', () => {
    const wrapper = mount(SearchHighlight, {
      props: {
        text:
          'Title: <em class="result">match</em> &amp; text<p>nested block</p><script>x</script>' +
          `<b style='color:red'>hit</b>&lt;img&gt;`
      }
    })
    expect(wrapper.text()).toBe('Title: match & textnested blockhit<img>')
    expect(wrapper.get('em').attributes()).toEqual({})
    expect(wrapper.get('b').attributes()).toEqual({})
    expect(wrapper.find('script, img, p').exists()).toBe(false)
  })
})
