import { expect, test } from '@playwright/test'
import { login } from './session'

const card = {
  id: 1,
  title: 'Article',
  description: 'Example',
  created: '2026-10-25',
  status: 0,
  link: ''
}

test('search retries the same query, opens without a cover and restores the loaded pages on Back', async ({
  page
}) => {
  await page.setViewportSize({ width: 390, height: 700 })
  const comments: string[] = []
  await page.route(
    /https:\/\/[^/]+\.disqus\.com\/embed\.js|https:\/\/giscus\.app\/client\.js/,
    (route) => {
      comments.push(new URL(route.request().url()).hostname)
      return route.fulfill({ contentType: 'application/javascript', body: '' })
    }
  )
  const requests: string[] = []
  const cover = Promise.withResolvers<void>()
  await page.route('**/slow-cover.png', async (route) => {
    await cover.promise
    await route.abort()
  })
  await page.route('**/api/search/public/blog?*', (route) => {
    const query = new URL(route.request().url()).searchParams
    if (query.get('allInfo') !== 'true') return route.fulfill({ json: { data: { content: [] } } })
    const pageNumber = Number(query.get('currentPage'))
    requests.push(`${query.get('keywords')}:${pageNumber}`)
    if (requests.length === 1) return route.abort()
    const content = Array.from({ length: 10 }, (_, i) => {
      const id = (pageNumber - 1) * 10 + i + 1
      return { ...card, id, title: `Result ${id}`, link: id === 1 ? '/slow-cover.png' : '' }
    })
    return route.fulfill({
      json: {
        data: { content, pageNumber, pageSize: 10, totalElements: 20, last: pageNumber === 2 }
      }
    })
  })
  await page.route('**/api/public/blog/info/15', (route) =>
    route.fulfill({
      json: {
        data: {
          ...card,
          id: 15,
          content:
            '## Start\n\n```js\nconst x = 1\n```\n\n' +
            'Text\n\n'.repeat(30) +
            '## End\n\n' +
            'Text\n\n'.repeat(60),
          nickname: 'Test',
          avatar: '',
          readCount: 1
        }
      }
    })
  )
  await page.goto('/blogs')
  await page.locator('.search-button').click()
  const input = page.locator('.search-bar input')
  await input.fill('  Vue SSR  ')
  await input.press('Enter')
  await expect(page).toHaveURL(/blogs\?q=Vue(\+|%20)SSR$/)
  await page.locator('.infinite-footer__error .el-link').click()
  try {
    await expect(page.getByRole('link', { name: 'Result 1', exact: true })).toBeVisible({
      timeout: 3000
    })
  } finally {
    cover.resolve()
  }
  await page.locator('.infinite-footer').scrollIntoViewIfNeeded()
  const link = page.getByRole('link', { name: 'Result 15', exact: true })
  await expect(link).toHaveAttribute('href', '/blog/15')
  await link.focus()
  const before = await page.evaluate(() => window.scrollY)
  expect(before).toBeGreaterThan(0)
  await link.press('Enter')
  await expect(page.locator('.md-editor-code pre')).toBeVisible()
  await page.locator('.catalogue-toggle').click()
  await page.locator('.affix').getByText('End', { exact: true }).click()
  await expect(page).toHaveURL(/\/blog\/15#1$/)
  expect(comments).toEqual([])
  await page.locator('#comment-div').scrollIntoViewIfNeeded()
  await expect.poll(() => comments.length).toBe(1)
  expect(comments[0]).toMatch(/disqus\.com$/)
  await page.getByRole('tab', { name: 'Giscus' }).click()
  await expect.poll(() => comments[1]).toBe('giscus.app')
  await page.goBack()
  await expect(link).toBeVisible()
  await expect.poll(() => page.evaluate(() => window.scrollY)).toBeCloseTo(before, 0)
  expect(requests).toEqual(['Vue SSR:1', 'Vue SSR:1', 'Vue SSR:2'])
})

test('admin article filters and page survive a detail visit without reusing stale rows', async ({
  page
}) => {
  const calls: string[] = []
  await page.route('**/api/sys/blog/blogs?*', (route) => {
    const params = new URL(route.request().url()).searchParams
    const pageNumber = Number(params.get('currentPage'))
    calls.push(`${params.get('keywords')}:${pageNumber}`)
    const row = {
      ...card,
      title: `Revision ${calls.length}`,
      content: 'Text',
      updated: card.created
    }
    return route.fulfill({
      json: { data: { content: [row], totalElements: 25, pageNumber, pageSize: 5 } }
    })
  })
  await page.route('**/api/public/blog/info/1', (route) =>
    route.fulfill({
      json: { data: { ...card, content: 'Text', nickname: 'Test', avatar: '', readCount: 1 } }
    })
  )
  await login(page, '/sys/blogs')
  const keyword = page.locator('.search-input input')
  await keyword.fill('vue')
  await keyword.press('Enter')
  await expect(page.locator('.el-table__body')).toContainText('Revision 2')
  await page.locator('.btn-next').click()
  await expect(page.locator('.el-table__body')).toContainText('Revision 3')
  await page
    .locator('.operation-actions')
    .getByRole('button', { name: /^(查看|check|view)$/i })
    .click()
  await expect(page.locator('.exhibit-title')).toHaveText('Article')
  await page.goBack()
  await expect(keyword).toHaveValue('vue')
  await expect(page.locator('.el-pager .is-active')).toHaveText('2')
  await expect(page.locator('.el-table__body')).toContainText('Revision 4')
  expect(calls).toEqual(['null:1', 'vue:1', 'vue:2', 'vue:2'])
})
