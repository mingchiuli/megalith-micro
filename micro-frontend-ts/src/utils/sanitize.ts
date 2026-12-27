import sanitize from 'sanitize-html'

// Only numeric KaTeX layout metrics, never arbitrary style declarations.
const mathLength = [/^-?(?:\d+|\d*\.\d+)em$/]
const sanitizeConfig: sanitize.IOptions = {
  allowedTags: [...sanitize.defaults.allowedTags, 'details', 'img', 'summary'],
  allowedAttributes: {
    '*': ['aria-*', 'class', 'data-line', 'id', 'role', 'title'],
    div: ['data-mermaid-revision', 'data-mermaid-block', 'data-closed'],
    span: ['style'],
    a: ['href', 'name', 'rel', 'target'],
    details: ['open'],
    col: ['span'],
    colgroup: ['span'],
    img: ['alt', 'height', 'loading', 'src', 'srcset', 'title', 'width'],
    li: ['value'],
    ol: ['start', 'type'],
    td: ['colspan', 'rowspan'],
    th: ['colspan', 'rowspan', 'scope'],
    time: ['datetime']
  },
  allowedSchemes: ['http', 'https', 'mailto', 'tel'],
  allowProtocolRelative: false,
  disallowedTagsMode: 'discard',
  nestingLimit: 100,
  allowedStyles: {
    span: {
      height: mathLength,
      top: mathLength,
      'border-bottom-width': mathLength,
      'min-width': mathLength,
      'margin-right': mathLength,
      'margin-left': mathLength,
      'padding-left': mathLength,
      'vertical-align': mathLength
    }
  }
}

export const sanitizeHtml = (html: string): string => sanitize(html, sanitizeConfig)
