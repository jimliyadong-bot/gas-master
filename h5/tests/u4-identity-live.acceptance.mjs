import assert from 'node:assert/strict'
import { pathToFileURL } from 'node:url'
import { join } from 'node:path'
import { writeFile, mkdtemp } from 'node:fs/promises'
import { tmpdir } from 'node:os'
import { createServer } from 'vite'

// All business APIs hit the real isolated Boot server. No API interception or fake permissions.
let input = ''
for await (const chunk of process.stdin) input += chunk
const f = JSON.parse(input); input = ''
const target = new URL(f.backend)
assert.equal(target.hostname, '127.0.0.1'); assert.equal(target.protocol, 'http:')
const { chromium } = await import(pathToFileURL(process.env.PLAYWRIGHT_MODULE).href)
let browser, server
const contexts = [], errors = []
const ajax = { Accept: 'application/json', 'X-Requested-With': 'XMLHttpRequest' }
try {
  if (f.mode === 'trace') {
    browser = await chromium.launch({ headless: true })
    const admin = await browser.newContext(); contexts.push(admin)
    const login = await admin.request.post(f.backend + '/login', { headers: ajax, form: { username: f.login, password: f.password, rememberMe: 'false' } })
    assert.equal((await login.json()).code, 0)
    await admin.request.get(f.backend + '/index')
    const page = await admin.newPage(); page.setDefaultTimeout(15000); page.on('pageerror', () => errors.push('trace'))
    await page.goto(f.backend + '/gas/order/detail/' + f.orderNo)
    await page.locator('#record-kind').selectOption('VERIFICATIONS')
    await page.locator('#records-message').getByText('第1页，共2条', { exact: true }).waitFor()
    const h5 = page.locator('#records-table tbody tr').filter({ hasText: 'H5用户' })
    const legacy = page.locator('#records-table tbody tr').filter({ hasText: '历史后台员工' })
    assert.equal(await h5.count(), 1); assert.equal(await legacy.count(), 1)
    assert.equal(await h5.locator('td').nth(2).innerText(), f.actorId)
    assert.equal(await legacy.locator('td').nth(2).innerText(), f.actorId)
    assert.equal(await h5.locator('td').nth(3).innerText(), f.actorName)
    assert.equal(await legacy.locator('td').nth(3).innerText(), '历史同号员工')
    assert.deepEqual(errors, [])
    await page.screenshot({ path: join(f.output, 'verification-actors.png'), fullPage: true })
    await writeFile(join(f.output, 'passed.json'), JSON.stringify({ result: 'U4_REAL_VERIFICATION_ACTOR_NAMESPACES_PASS', apiInterception: false }))
  } else {
  server = await createServer({ cacheDir: await mkdtemp(join(tmpdir(), 'gas-u4-vite-')), server: { host: '127.0.0.1', port: 0, strictPort: false, proxy: { '/api': { target: f.backend, changeOrigin: true } } }, logLevel: 'error' })
  await server.listen()
  const origin = 'http://127.0.0.1:' + server.httpServer.address().port
  browser = await chromium.launch({ headless: true })
  const pages = {}
  for (const [role, token, button] of [['consumer', f.consumerToken, '我的订单 / 下单'], ['staff', f.staffToken, '员工工作台'], ['manager', f.managerToken, '本站采购 / 补货 / 库存']]) {
    const context = await browser.newContext({ viewport: { width: 390, height: 844 } }); contexts.push(context)
    await context.addInitScript(value => localStorage.setItem('h5_token', value), token)
    const page = await context.newPage(); page.setDefaultTimeout(15000); page.on('pageerror', () => errors.push(role))
    await page.goto(origin + '/index'); await page.getByRole('button', { name: button, exact: true }).waitFor()
    await page.screenshot({ path: join(f.output, role + '.png'), fullPage: true }); pages[role] = page
  }
  await pages.staff.goto(origin + '/staff'); await pages.staff.getByText('本人当班', { exact: true }).waitFor()
  const manager = pages.manager
  await manager.goto(origin + '/manager/batches/new')
  await manager.getByPlaceholder('数量（m³），最多两位小数').fill('25')
  await manager.getByPlaceholder('最多四位小数').fill('3')
  await manager.getByRole('button', { name: '核对并建立批次' }).click()
  await manager.locator('.van-dialog__confirm').click()
  await manager.getByRole('button', { name: '查看批次并补货' }).click()
  await manager.getByPlaceholder('请输入本次实际到货（m³）').fill('10')
  await manager.getByRole('button', { name: '核对并提交入库' }).click()
  await manager.locator('.van-dialog__confirm').click()
  await manager.getByText(/补货已成功，入库记录/).waitFor()
  await manager.locator('.van-dialog').waitFor({ state: 'hidden' })
  await manager.waitForFunction(() => !document.querySelector('.van-button--loading'))
  await manager.screenshot({ path: join(f.output, 'manager-receipt.png'), fullPage: true })
  const admin = await browser.newContext(); contexts.push(admin)
  const login = await admin.request.post(f.backend + '/login', { headers: ajax, form: { username: f.login, password: f.password, rememberMe: 'false' } })
  assert.equal((await login.json()).code, 0)
  await admin.request.get(f.backend + '/index')
  const page = await admin.newPage(); page.setDefaultTimeout(15000); page.on('pageerror', () => errors.push('admin')); page.on('dialog', dialog => dialog.accept())
  await page.goto(f.backend + '/gas/h5User')
  await page.locator('#search input[name=phone]').fill(f.phone)
  const searched = page.waitForResponse(response => new URL(response.url()).pathname === '/gas/h5User/list' && new URLSearchParams(response.request().postData()).get('phone') === f.phone)
  await page.locator('#search button[type=submit]').click(); await (await searched).finished()
  await page.locator('#users tr').filter({ has: page.locator('td:first-child', { hasText: new RegExp('^' + f.memberId + '$') }) }).getByRole('button', { name: '详情' }).click()
  await page.locator('#action').selectOption('BIND'); await page.locator('#work-role').selectOption('STAFF')
  await page.locator('#station').selectOption(f.stationId); await page.locator('#reason').fill('U4真实页面分配身份')
  await page.getByRole('button', { name: '确认操作', exact: true }).click()
  await page.getByText('操作成功，旧H5会话已失效；用户重新登录后读取新身份', { exact: true }).waitFor()
  const stale = await admin.request.get(f.backend + '/api/h5/c/me', { headers: { Authorization: 'Bearer ' + f.consumerToken } })
  assert.equal(stale.status(), 401)
  await page.screenshot({ path: join(f.output, 'admin-binding.png'), fullPage: true })
  assert.deepEqual(errors, [])
  await writeFile(join(f.output, 'passed.json'), JSON.stringify({ result: 'U4_REAL_THREE_PERSONAS_MANAGER_RECEIPT_ADMIN_BIND_PASS', apiInterception: false }))
  }
} finally {
  for (const context of contexts) await context.close()
  await browser?.close(); await server?.close()
}
