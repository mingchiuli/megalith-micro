import { expect, test, type Locator, type Page } from '@playwright/test'
import { login } from './session'

const phone = { width: 320, height: 720 }
const article = {
  id: 1,
  title: '标题' + 'LongTitle'.repeat(8),
  description: 'Responsive layout',
  created: '2026-10-25',
  link: '',
  readCount: 1
}

async function fitsHorizontally(element: Locator) {
  await expect(element).toBeVisible()
  await expect
    .poll(() => element.evaluate((node) => node.scrollWidth - node.clientWidth))
    .toBeLessThanOrEqual(1)
}

test('wide Markdown scrolls inside the table, not the reading column', async ({ page }) => {
  await page.setViewportSize(phone)
  await page.route('**/api/public/blog/recommendations*', (route) =>
    route.fulfill({
      json: { msg: 'OK', data: { content: [article], hasMore: false, restart: false } }
    })
  )
  const content = [
    '## ' + article.title,
    '|' + ' Column |'.repeat(12),
    '|' + ' --- |'.repeat(12),
    '|' + ' value |'.repeat(12),
    '',
    '```ts',
    'const text = "' + 'abc'.repeat(150) + '"',
    '```',
    '',
    '![wide](/layout.svg)',
    ...Array.from({ length: 32 }, (_, i) => `\n## Section ${i}\n`)
  ].join('\n')
  await page.route('**/layout.svg', (route) =>
    route.fulfill({
      contentType: 'image/svg+xml',
      body: '<svg xmlns="http://www.w3.org/2000/svg" width="2048" height="1024"/>'
    })
  )
  await page.route('**/api/public/blog/info/1', (route) =>
    route.fulfill({
      json: { msg: 'OK', data: { ...article, content, avatar: '', nickname: 'Reader' } }
    })
  )
  await page.goto('/')
  await page.locator('.intro-notebook-icon').click()
  await fitsHorizontally(page.locator('.el-card .title'))
  await page.locator('.el-card .title').click()
  const preview = page.locator('.md-editor-preview')
  const table = preview.locator('table')
  await expect(table).toBeVisible()
  await expect(preview.locator('img')).toHaveJSProperty('naturalWidth', 2048)
  await expect(preview.locator('pre')).toBeVisible()
  const block = preview.locator('details.md-editor-code')
  await expect(block).toHaveJSProperty('open', true)
  await block.locator('summary').press('Enter')
  await expect(block).toHaveJSProperty('open', false)
  await block.locator('summary').press('Enter')
  await expect(block).toHaveJSProperty('open', true)
  await fitsHorizontally(preview)
  expect(
    await table.evaluate((node) => {
      node.scrollLeft = node.scrollWidth
      return node.scrollLeft
    })
  ).toBeGreaterThan(0)
  await page.setViewportSize({ width: 1440, height: 720 })
  const catalogue = page.locator('.affix')
  await fitsHorizontally(catalogue)
  await fitsHorizontally(catalogue.locator('.el-tree-node__label').first())
  await catalogue.getByText('Section 31', { exact: true }).scrollIntoViewIfNeeded()
  await expect(catalogue.getByText('Section 31', { exact: true })).toBeInViewport()
})

async function openAdminList(page: Page) {
  await page.route('**/api/sys/blog/blogs*', (route) =>
    route.fulfill({
      json: {
        msg: 'OK',
        data: {
          content: [{ ...article, status: 1, updated: article.created, content: 'Text' }],
          totalElements: 125,
          pageSize: 5,
          pageNumber: 1
        }
      }
    })
  )
  await login(page, '/sys/blogs')
}

test('phone admin keeps the pager and all article actions reachable', async ({ page }) => {
  await page.setViewportSize(phone)
  await openAdminList(page)
  const actions = page.locator('.operation-actions')
  await expect(actions.locator('button').first()).toBeVisible()
  await fitsHorizontally(page.locator('main'))
  await fitsHorizontally(page.locator('.button-form'))
  await fitsHorizontally(page.locator('.el-pagination'))
  await page.locator('.el-date-editor input').first().click()
  const picker = page.locator('.el-date-range-picker:visible')
  await fitsHorizontally(picker)
  await expect(picker).toBeInViewport({ ratio: 0.99 })
  await picker.locator('.el-date-range-picker__time-header input').nth(1).click()
  await expect(picker.locator('.el-time-panel:visible')).toBeInViewport({ ratio: 0.99 })
  await page.locator('.header-title').click()
  await expect(picker).toHaveCount(0)
  const numbers = page.locator('.el-pager li')
  await expect(numbers.first()).toBeVisible()
  await expect
    .poll(() =>
      numbers.evaluateAll(
        (items) => new Set(items.map((item) => item.getBoundingClientRect().top)).size
      )
    )
    .toBe(1)
  await actions.locator('button').last().scrollIntoViewIfNeeded()
  await fitsHorizontally(actions)
  for (const button of await actions.locator('button').all()) {
    await expect(button).toBeInViewport({ ratio: 0.98 })
  }
  await page.setViewportSize({ width: 1280, height: 800 })
  await expect(page.locator('td.operation-column')).toHaveCSS('position', 'sticky')
})

test('landscape editor fits the viewport with a scrollable toolbar', async ({ page }) => {
  await page.setViewportSize({ width: 844, height: 390 })
  await page.emulateMedia({ colorScheme: 'dark', reducedMotion: 'reduce' })
  await page.route('**/api/sys/blog/edit/pull/echo*', (route) =>
    route.fulfill({
      json: {
        msg: 'OK',
        data: {
          ...article,
          userId: 1,
          content: '',
          status: 0,
          collaborationEpoch: 'layout',
          sensitiveContentList: [],
          permissions: {
            manageMetadata: true,
            manageAssets: true,
            commit: false,
            collaborate: false
          }
        }
      }
    })
  )
  await page.route('**/api/sys/blog/edit/ticket*', (route) => route.abort())
  await openAdminList(page)
  await page.getByRole('button', { name: /^(edit|编辑)$/i }).click()
  const editor = page.locator('#md-editor')
  await fitsHorizontally(editor)
  await editor.scrollIntoViewIfNeeded()
  await expect(editor).toBeInViewport({ ratio: 0.99 })
  const lastTool = editor.locator('.md-editor-toolbar-item').last()
  await lastTool.scrollIntoViewIfNeeded()
  await expect(lastTool).toBeInViewport({ ratio: 0.99 })
  await fitsHorizontally(page.locator('main'))
})
