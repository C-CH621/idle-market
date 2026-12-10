import test from 'node:test'
import assert from 'node:assert/strict'
import { api } from './api.js'

test('api uses generic network error message and sets network flag', async () => {
  const originalFetch = globalThis.fetch
  globalThis.fetch = async () => { throw new TypeError('fetch failed') }
  try {
    await assert.rejects(api('/api/trade/listings'), error => {
      assert.equal(error.message, '网络连接失败，请检查网络后重试。')
      assert.equal(error.network, true)
      assert.equal(error.timeout, false)
      assert.equal(error.status, undefined)
      return true
    })
  } finally { globalThis.fetch = originalFetch }
})

test('api aborts timed out requests and sets timeout flag', async () => {
  const originalFetch = globalThis.fetch
  globalThis.fetch = async (_path, {signal}) => new Promise((_resolve, reject) => {
    signal.addEventListener('abort', () => reject(new DOMException('Aborted', 'AbortError')))
  })
  try {
    await assert.rejects(api('/api/trade/listings', {timeoutMs: 20}), error => {
      assert.equal(error.message, '请求超时，已保留当前填写内容。')
      assert.equal(error.timeout, true)
      assert.equal(error.network, false)
      assert.equal(error.status, undefined)
      return true
    })
  } finally { globalThis.fetch = originalFetch }
})

test('api preserves HTTP status and payload for error responses like 401 and 422', async () => {
  const originalFetch = globalThis.fetch
  globalThis.fetch = async () => new Response(JSON.stringify({message: '用户名或密码错误'}), {status: 401, headers: {'Content-Type': 'application/json'}})
  try {
    await assert.rejects(api('/api/auth/login', {method: 'POST', body: {username: 'u', password: 'p'}}), error => {
      assert.equal(error.message, '用户名或密码错误')
      assert.equal(error.status, 401)
      assert.deepEqual(error.data, {message: '用户名或密码错误'})
      assert.equal(error.network, undefined)
      assert.equal(error.timeout, undefined)
      return true
    })
  } finally { globalThis.fetch = originalFetch }
})
