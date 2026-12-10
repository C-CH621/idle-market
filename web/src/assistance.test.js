import test from 'node:test'
import assert from 'node:assert/strict'
import { requestAssistance, requestAdvisor, referenceYuan, DRAFT_STYLES, draftStyleLabel, ADVISOR_UNAVAILABLE_MESSAGE } from './assistance.js'

test('AI service stopped: drafts, quotes and audit fall back to trade with original payload', async () => {
  const expectedFallback = {
    drafts: '/api/trade/drafts/template',
    quotes: '/api/trade/quotes',
    audit: '/api/trade/drafts/audit'
  }
  for (const kind of ['drafts', 'quotes', 'audit']) {
    const payload = {skuId: 'phone.iphone17.8.256', style: 'sincere', selections: {'phone.repair': ['phone.repair.unknown']}}
    const calls = [], fallback = {generationSource: kind === 'drafts' ? 'TEMPLATE' : kind === 'quotes' ? 'STATISTICS' : 'RULES'}
    const request = async (path, options) => { calls.push({path, options}); if (calls.length === 1) throw Object.assign(new Error('unavailable'), {status: 502}); return fallback }
    assert.equal(await requestAssistance(kind, payload, 'test-token', request), fallback)
    assert.equal(calls[0].options.timeoutMs, 38000)
    assert.equal(calls[1].path, expectedFallback[kind])
    assert.equal(calls[1].options.timeoutMs, 5000)
    assert.equal(calls[1].options.body, payload); assert.equal(calls[1].options.token, 'test-token')
  }
})
test('network timeout falls back, while authentication and missing options remain visible', async () => {
  let calls = 0
  await requestAssistance('drafts', {}, '', async () => { if (++calls === 1) throw new Error('timeout'); return {generationSource: 'TEMPLATE'} })
  assert.equal(calls, 2)
  for (const status of [400, 401, 403, 422]) {
    let attempts = 0
    await assert.rejects(requestAssistance('quotes', {}, '', async () => { attempts++; throw Object.assign(new Error('invalid'), {status}) }), {status})
    assert.equal(attempts, 1)
  }
  let auditAttempts = 0
  await assert.rejects(requestAssistance('audit', {}, '', async () => { auditAttempts++; throw Object.assign(new Error('invalid'), {status: 422}) }), {status: 422})
  assert.equal(auditAttempts, 1)
})
test('successful AI result is preserved and Fen rounds only for display; insufficient data stays null', async () => {
  const result = {generationSource: 'AI_TOOL', quote: {medianFen: 170050}}
  assert.equal(await requestAssistance('quotes', {}, '', async () => result), result)
  assert.equal(referenceYuan(170049), 1700); assert.equal(referenceYuan(170050), 1701)
  assert.equal(referenceYuan(null), null); assert.equal(referenceYuan(undefined), null)
})
test('draft style helpers expose all three styles and default cleanly', () => {
  assert.deepEqual(DRAFT_STYLES.map(s => s.id), ['objective', 'sincere', 'concise'])
  assert.equal(draftStyleLabel('objective'), '客观参数')
  assert.equal(draftStyleLabel('sincere'), '自用真诚')
  assert.equal(draftStyleLabel('concise'), '极简速出')
  assert.equal(draftStyleLabel('unknown'), '客观参数')
})
test('requestAdvisor posts to /api/ai/advisor with 38s timeout and surfaces clean offline degradation on 5xx/network', async () => {
  const payload = {query: '预算 5000 内买手机', history: [], preferredCategory: 'phone', maxBudgetFen: 500000}
  const expected = {generationSource: 'AI_AGENT', reply: '推荐两款手机', recommendations: []}
  const calls = []
  const okReq = async (path, options) => { calls.push({path, options}); return expected }
  assert.equal(await requestAdvisor(payload, 'buyer-jwt', okReq), expected)
  assert.equal(calls[0].path, '/api/ai/advisor')
  assert.equal(calls[0].options.method, 'POST')
  assert.equal(calls[0].options.token, 'buyer-jwt')
  assert.equal(calls[0].options.timeoutMs, 38000)
  assert.equal(calls[0].options.body, payload)

  for (const status of [502, 503, 504]) {
    let attempts = 0
    await assert.rejects(
      requestAdvisor(payload, 'buyer-jwt', async () => { attempts++; throw Object.assign(new Error('down'), {status}) }),
      err => err.aiUnavailable === true && err.status === status && err.message === ADVISOR_UNAVAILABLE_MESSAGE
    )
    assert.equal(attempts, 1)
  }

  await assert.rejects(
    requestAdvisor(payload, 'buyer-jwt', async () => { throw Object.assign(new Error('net'), {network: true}) }),
    err => err.aiUnavailable === true && err.network === true && err.message === ADVISOR_UNAVAILABLE_MESSAGE
  )

  for (const status of [400, 401]) {
    await assert.rejects(
      requestAdvisor(payload, 'buyer-jwt', async () => { throw Object.assign(new Error('client error'), {status}) }),
      err => err.status === status && !err.aiUnavailable
    )
  }
})
