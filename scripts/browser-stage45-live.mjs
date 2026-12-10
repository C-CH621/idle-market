// Real local identity/trade/Nginx, with the entire ai process already stopped by the caller.
// Creates one local acceptance listing. No screenshots, recording or external model calls.
import { createRequire } from 'node:module'
import { readFileSync, writeFileSync, mkdirSync } from 'node:fs'
import { randomUUID } from 'node:crypto'
import assert from 'node:assert/strict'
const require = createRequire(new URL('../web/package.json', import.meta.url))
const { chromium } = require('playwright')
const catalog = JSON.parse(readFileSync(new URL('../data/catalog.json', import.meta.url)))
const base = process.env.BASE_URL || 'http://127.0.0.1:8080'
const browser = await chromium.launch({channel: 'msedge', headless: true})
const results = [], errors = []
const pass = scenario => { results.push({scenario, passed: true}); console.log(`PASS ${scenario}`) }
try {
  const page = await browser.newPage({viewport: {width: 1440, height: 1100}})
  page.on('pageerror', error => errors.push(error.message))
  await page.goto(`${base}/#publish`)
  await page.getByTestId('nav-login').click(); await page.getByTestId('auth-switch').click()
  await page.locator('#username').fill(`s45live_${randomUUID().replaceAll('-', '').slice(0, 10)}`)
  await page.locator('#password').fill(`Local-only-${randomUUID()}`); await page.getByTestId('auth-submit').click()
  await page.getByTestId('current-user').waitFor(); await page.getByTestId('nav-publish').click()
  async function fill(skuId, extras = {}) {
    const c = catalog.categories.find(c => skuId.startsWith(`${c.id}.`)), sku = c.skus.find(s => s.id === skuId)
    await page.locator(`select[id="${c.id}.brand"]`).waitFor()
    for (const field of c.fields) {
      if (field.kind === 'configuration') await page.locator(`select[id="${field.id}"]`).selectOption(sku.configuration[field.id])
      else await page.locator(`input[value="${extras[field.id] || field.options[0].id}"]`).check()
    }
  }
  await fill('phone.iphone17.8.256', {'phone.repair': 'phone.repair.unknown', 'phone.defects': 'phone.defects.frame_dent', 'phone.accessories': 'phone.accessories.cable'})
  let aiResponse = page.waitForResponse(r => r.url().endsWith('/api/ai/drafts'))
  await page.getByTestId('ai-draft').click(); assert.equal((await aiResponse).status(), 502)
  await page.getByTestId('draft-card').filter({hasText: '智能草稿'}).waitFor()
  const text = await page.getByTestId('draft-card').innerText()
  for (const fact of ['维修情况：未知', '边框磕碰', '数据线']) assert.ok(text.includes(fact), fact)
  await page.getByTestId('apply-draft').click(); pass('entire ai process stopped: real trade template preserves unknown, defects and accessories')
  await page.locator('#listing-price').fill('4399.37')
  aiResponse = page.waitForResponse(r => r.url().endsWith('/api/ai/quotes'))
  await page.getByTestId('ai-quote').click(); assert.equal((await aiResponse).status(), 502)
  await page.getByTestId('quote-card').filter({hasText: '行情统计'}).waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /近期行情参考[\s\S]*4,200[\s\S]*4,100[\s\S]*4,300[\s\S]*5 条/)
  assert.equal(await page.locator('#listing-price').inputValue(), '4399.37')
  await page.getByTestId('confirm-price').check()
  const publishResponse = page.waitForResponse(r => r.url().endsWith('/api/trade/listings') && r.request().method() === 'POST')
  await page.getByTestId('publish-submit').click(); const response = await publishResponse
  assert.equal(response.status(), 201, await response.text()); const {listingId} = await response.json()
  await page.getByTestId('listing-detail').filter({hasText: listingId}).waitFor()
  const saved = await (await page.request.get(`${base}/api/trade/listings/${listingId}`)).json()
  assert.equal(saved.priceFen, 439937); assert.match(saved.description, /维修情况：未知/)
  assert.deepEqual(saved.selections['phone.defects'], ['phone.defects.frame_dent'])
  pass('real Nginx 502 falls back to trade statistics; seller manually publishes 439937 Fen')
  await page.getByTestId('nav-publish').click(); await page.getByTestId('category-laptop').click(); await fill('laptop.air_m5.24.1024')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('insufficient-samples').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /2 条/); assert.equal(await page.getByTestId('apply-quote').count(), 0)
  await page.locator('#listing-price').fill('8599'); assert.equal(await page.getByTestId('publish-submit').isDisabled(), false)
  await page.getByTestId('category-pad').click(); await fill('pad.ipad_pro_11_m5.16.1024.cellular')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('insufficient-samples').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /2 条/); assert.equal(await page.getByTestId('apply-quote').count(), 0)
  await page.setViewportSize({width: 390, height: 844}); assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  assert.deepEqual(errors, []); pass('real two-sample laptop/pad stay unpriced; manual controls and mobile layout remain available')
  const evidence = new URL('../docs/evidence/local/', import.meta.url); mkdirSync(evidence, {recursive: true})
  writeFileSync(new URL('browser-stage45-live.json', evidence), JSON.stringify({mode: 'entire ai process stopped; real local services', screenshots: 'manual only', listingId, priceFen: saved.priceFen, results}, null, 2)+'\n')
  console.log(`All ${results.length} live AI-down browser checks passed.`)
} finally { await browser.close() }
