import { test } from 'node:test'
import assert from 'node:assert/strict'
import vm from 'node:vm'
import { readFileSync } from 'node:fs'
import { webcrypto } from 'node:crypto'

const script = readFileSync(new URL('../../main/resources/static/ruoyi/js/admin-write.js', import.meta.url), 'utf8')
function browser() {
  const pending = new Map()
  const calls = []
  const $ = form => ({ serialize: () => new URLSearchParams({ amount: form.elements.amount.value }).toString() })
  $.operate = { save: (url, body, respond) => calls.push({ params: new URLSearchParams(body), respond }) }
  $.modal = { alertWarning() {} }
  const context = vm.createContext({ $, URLSearchParams, crypto: webcrypto, sessionStorage: {
    getItem: key => pending.get(key) ?? null, setItem: (key, value) => pending.set(key, value),
    removeItem: key => pending.delete(key)
  } })
  vm.runInContext(script, context)
  function open(actor = '27') {
    const form = { elements: { amount: { value: '3.00' } } }
    return { amount: form.elements.amount, submit: context.bindAdminWrite(form, '/gas/purchase/payment/add', actor) }
  }
  return { open, calls }
}

test('unknown responses and reload keep one identifier and the original values', () => {
  const { open, calls } = browser()
  open().submit()
  const id = calls[0].params.get('requestId')
  const retry = open()
  retry.amount.value = '4.00'
  retry.submit()
  assert.equal(retry.amount.value, '3.00')
  assert.equal(calls.length, 1)
  retry.submit()
  assert.equal(calls[1].params.get('requestId'), id)
  calls[1].respond({ code: 500, adminWriteRejected: id })
  retry.amount.value = '4.00'
  retry.submit()
  assert.equal(calls.length, 2)
  calls[0].respond({ code: 0 })
  retry.submit()
  assert.notEqual(calls[2].params.get('requestId'), id)
})

test('first confirmed rejection allows correction and separates operators', () => {
  const { open, calls } = browser()
  const form = open()
  form.submit()
  const id = calls[0].params.get('requestId')
  calls[0].respond({ code: 500, adminWriteRejected: id })
  form.amount.value = '4.00'
  form.submit()
  assert.equal(calls[1].params.get('amount'), '4.00')
  assert.equal(calls[1].params.get('requestId'), id)
  open('28').submit()
  assert.notEqual(calls[2].params.get('requestId'), id)
})
