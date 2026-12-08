import { test, before, after } from 'node:test'
import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { join } from 'node:path'
import { createServer } from 'vite'

// Real Vue pages/browser cookies, all /api requests intercepted. No business backend or DB.
const enabled = !!process.env.PLAYWRIGHT_MODULE
let server, browser, origin, shots
before(async () => {
  if (!enabled) return
  const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
  server = await createServer({ cacheDir: await mkdtemp(join(tmpdir(), 'gas-mock-login-vite-')), server: { host: '127.0.0.1', port: 0 }, logLevel: 'error' })
  await server.listen()
  origin = `http://127.0.0.1:${server.httpServer.address().port}`
  browser = await chromium.launch({ headless: true })
  shots = await mkdtemp(join(tmpdir(), 'gas-mock-login-browser-'))
  console.log(`Mock login screenshots: ${shots}`)
})
after(async () => { try { await browser?.close() } finally { await server?.close() } })

const users = [
  { code: 'test-user-1', label: '加气员' },
  { code: 'test-user-2', label: '站点管理员' },
  { code: 'test-user-3', label: '待定' },
  { code: 'MOCK', label: '消费者' }
]
async function fixture(width = 390) {
  const context = await browser.newContext({ viewport: { width, height: 844 } })
  const state = { mode: true, failOptions: false, expire: false, sequence: 0,
    errors: [], unexpected: [], authorizations: [], optionHeaders: [], profiles: new Map(), tokens: new Map(), codes: new Map() }
  for (const [i, user] of users.entries()) state.profiles.set(user.code, {
    memberId: i + 101, role: 'MEMBER', phoneBound: false, phone: '', stationId: null, authVersion: 1
  })
  const newToken = code => { const token = `fixture-${code}-${++state.sequence}`; state.tokens.set(token, code); return token }
  const page = await context.newPage()
  page.setDefaultTimeout(10000)
  page.on('pageerror', e => state.errors.push(e.message))
  await context.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    if (!path.startsWith('/api/')) return route.continue()
    const headers = await request.allHeaders()
    const selected = /(?:^|;\s*)gas_mock_user=([^;]+)/.exec(headers.cookie || '')?.[1] || 'MOCK'
    const ok = data => route.fulfill({ json: { code: 0, data } })
    if (path === '/api/h5/wx/login-options') {
      state.optionHeaders.push(headers)
      if (state.failOptions) return route.fulfill({ status: 503, json: { code: 500 } })
      return ok({ mockMode: state.mode, users: state.mode ? users : [], selectedUser: selected })
    }
    if (path === '/api/h5/wx/authorize') {
      state.authorizations.push({ explicit: url.searchParams.get('mockUser'), selected })
      if (!state.mode) return route.fulfill({ contentType: 'text/html', body: 'Fixture real OAuth destination' })
      const code = url.searchParams.get('mockUser') || selected
      assert.ok(state.profiles.has(code))
      const loginCode = `login-${++state.sequence}`
      state.codes.set(loginCode, newToken(code))
      return route.fulfill({ status: 302, headers: {
        location: `${url.searchParams.get('redirect') || '/index'}?h5_code=${loginCode}`,
        'set-cookie': `gas_mock_user=${code}; Path=/api/h5/wx; HttpOnly; SameSite=Lax`
      } })
    }
    if (path === '/api/h5/wx/exchange') {
      const code = url.searchParams.get('code'), token = state.codes.get(code)
      assert.ok(token, 'login code must be issued and single-use')
      state.codes.delete(code)
      return ok(token)
    }
    const token = headers.authorization?.replace(/^Bearer /, '')
    const code = state.tokens.get(token)
    if (path === '/api/h5/c/me') {
      if (state.expire) { state.expire = false; return route.fulfill({ status: 401, json: { msg: 'expired' } }) }
      assert.ok(code, 'profile must use an issued token')
      return ok(state.profiles.get(code))
    }
    if (path === '/api/h5/sms/send-code') { assert.ok(code); return ok(null) }
    if (path === '/api/h5/sms/bind-phone') {
      assert.ok(code)
      const input = request.postDataJSON()
      assert.equal(input.code, '123456')
      Object.assign(state.profiles.get(code), { phone: input.phone, phoneBound: true })
      return route.fulfill({ json: { code: 0, token: newToken(code) } })
    }
    state.unexpected.push(`${request.method()} ${path}`)
    return route.fulfill({ status: 500, json: { code: 500, msg: 'Unexpected fixture API' } })
  })
  const clean = async () => {
    await context.close()
    assert.deepEqual(state.errors, [])
    assert.deepEqual(state.unexpected, [])
    assert.ok(state.optionHeaders.every(headers => !headers.authorization), 'capability discovery never carries old credentials')
  }
  return { context, page, state, clean }
}

async function selectUser(page, number) {
  const label = users[number - 1].label
  await page.getByRole('button', { name: label, exact: true }).click()
  await page.getByRole('button', { name: '验证手机号', exact: true }).waitFor()
  await page.locator('.mock-login-hint').filter({ hasText: `本浏览器上次选择：${label}` }).waitFor()
  assert.ok(!page.url().includes('h5_code='), 'exchange code removed from address')
}

test('three independent browsers log in, bind different phones, and only profile API changes roles', { skip: !enabled, timeout: 90000 }, async () => {
  const sessions = []
  try {
    for (let n = 1; n <= 3; n++) {
      const session = await fixture(), { page, state } = session
      sessions.push(session)
      await page.goto(`${origin}/index`)
      await selectUser(page, n)
      assert.equal(await page.locator('.identity-copy strong').innerText(), '消费者')
      await page.getByRole('button', { name: '验证手机号', exact: true }).click()
      await page.getByPlaceholder('请输入 11 位手机号').fill(`1380000000${n}`)
      await page.getByRole('button', { name: '获取验证码', exact: true }).click()
      await page.getByPlaceholder('6 位验证码').fill('123456')
      await page.getByRole('button', { name: '绑定', exact: true }).click()
      await page.waitForURL('**/mine')
      await page.getByText(`1380000000${n}`, { exact: true }).first().waitFor()
      assert.equal(state.profiles.get(`test-user-${n}`).phone, `1380000000${n}`)
      assert.equal(state.profiles.get(`test-user-${n}`).role, 'MEMBER')
    }
    assert.equal(new Set(await Promise.all(sessions.map(s => s.page.evaluate(() => localStorage.getItem('h5_token'))))).size, 3)
    const roles = ['MEMBER', 'STAFF', 'STATION_ADMIN'], labels = ['消费者', '加气员', '站点管理员']
    for (let i = 0; i < sessions.length; i++) {
      const { page, state, context } = sessions[i]
      // Simulates an admin assignment response; this test never grants real roles or touches DB.
      Object.assign(state.profiles.get(`test-user-${i + 1}`), { role: roles[i], stationId: i ? 7 : null })
      state.expire = true
      await page.goto(`${origin}/index`)
      await page.locator('.identity-copy strong').filter({ hasText: labels[i] }).waitFor()
      assert.equal(state.authorizations.at(-1).explicit, null, '401 uses normal automatic authorization')
      assert.equal(state.authorizations.at(-1).selected, `test-user-${i + 1}`, 'cookie restores same persona')
      assert.equal((await context.cookies()).find(c => c.name === 'gas_mock_user').value, `test-user-${i + 1}`)
      await page.screenshot({ path: join(shots, `persona-${i + 1}.png`), fullPage: true })
    }
  } finally { for (const session of sessions) await session.clean() }
})

test('switching preserves business drafts, original account, and logout remembers selection', { skip: !enabled, timeout: 60000 }, async () => {
  const { page, state, clean } = await fixture()
  try {
    await page.goto(`${origin}/index`)
    await selectUser(page, 1)
    await page.evaluate(() => { localStorage.setItem('business-draft', 'keep'); sessionStorage.setItem('pending-attempt', 'keep') })
    await selectUser(page, 2)
    assert.equal(await page.evaluate(() => localStorage.getItem('business-draft')), 'keep')
    assert.equal(await page.evaluate(() => sessionStorage.getItem('pending-attempt')), 'keep')
    await page.goto(`${origin}/mine`)
    await page.getByRole('button', { name: '退出登录', exact: true }).click()
    await page.getByRole('button', { name: '继续上次测试登录' }).click()
    await page.getByRole('button', { name: '验证手机号', exact: true }).waitFor()
    assert.equal(state.authorizations.at(-1).selected, 'test-user-2')
    assert.equal(state.authorizations.at(-1).explicit, null)
    await page.getByRole('button', { name: '消费者', exact: true }).click()
    await page.locator('.mock-login-hint').filter({ hasText: '本浏览器上次选择：消费者' }).waitFor()
    assert.equal(state.tokens.get(await page.evaluate(() => localStorage.getItem('h5_token'))), 'MOCK')
  } finally { await clean() }
})

test('real mode hides mock users despite previous cookie and uses ordinary authorization', { skip: !enabled, timeout: 40000 }, async () => {
  const { page, state, clean } = await fixture()
  try {
    await page.goto(`${origin}/index`)
    await selectUser(page, 3)
    state.mode = false
    await page.evaluate(() => localStorage.removeItem('h5_token'))
    await page.reload()
    await page.waitForFunction(() => { const b = document.querySelector('.hero-action'); return b && !b.disabled })
    assert.equal(await page.locator('.mock-login-panel').count(), 0)
    await page.getByRole('button', { name: '微信授权登录' }).click()
    await page.getByText('Fixture real OAuth destination', { exact: true }).waitFor()
    assert.equal(state.authorizations.at(-1).explicit, null)
  } finally { await clean() }
})

test('capability failure blocks accidental default login, retries, and layouts fit mobile/desktop', { skip: !enabled, timeout: 60000 }, async () => {
  const { page, state, clean } = await fixture(320)
  try {
    state.failOptions = true
    await page.goto(`${origin}/index`)
    await page.locator('.mock-login-error').waitFor()
    assert.equal(await page.locator('.hero-action').isDisabled(), true)
    assert.equal(state.authorizations.length, 0)
    state.failOptions = false
    await page.getByRole('button', { name: '重试', exact: true }).click()
    await page.getByRole('button', { name: '待定', exact: true }).waitFor()
    for (const width of [320, 390, 1440]) {
      await page.setViewportSize({ width, height: 900 })
      await page.evaluate(() => document.fonts.ready)
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1))
      assert.equal(await page.locator('.mock-login-users button').count(), 4)
      for (const button of await page.locator('.mock-login-users button').all()) {
        assert.ok((await button.boundingBox()).height >= 42)
      }
      await page.screenshot({ path: join(shots, `login-${width}.png`), fullPage: true })
    }
  } finally { await clean() }
})
