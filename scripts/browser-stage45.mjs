// Fixed API doubles against the actual built Vue app. DOM checks only; screenshots stay manual.
import { createRequire } from 'node:module'
import { readFileSync, writeFileSync, existsSync, mkdirSync } from 'node:fs'
import { createServer } from 'node:http'
import { resolve, extname } from 'node:path'
import { randomUUID } from 'node:crypto'
import assert from 'node:assert/strict'
const require = createRequire(new URL('../web/package.json', import.meta.url))
const { chromium } = require('playwright')
const dictionary = JSON.parse(readFileSync(new URL('../data/catalog.json', import.meta.url)))
// fileURLToPath handles both the Chinese checkout path and Windows drive letters.
const { fileURLToPath } = await import('node:url')
const dist = fileURLToPath(new URL('../web/dist/', import.meta.url))
if (!existsSync(resolve(dist, 'index.html'))) throw new Error('Build web before running browser-stage45.mjs')
const server = createServer((request, response) => {
  const pathname = decodeURIComponent(new URL(request.url, 'http://localhost').pathname)
  const file = resolve(dist, `.${pathname === '/' ? '/index.html' : pathname}`)
  if (!file.startsWith(resolve(dist) + '\\') && !file.startsWith(resolve(dist) + '/')) { response.writeHead(404).end(); return }
  try { response.setHeader('Content-Type', ({'.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8', '.css': 'text/css; charset=utf-8'})[extname(file)] || 'application/octet-stream'); response.end(readFileSync(file)) }
  catch { response.writeHead(404).end() }
})
await new Promise(resolve => server.listen(0, '127.0.0.1', resolve))
const base = `http://127.0.0.1:${server.address().port}`
const browser = await chromium.launch({channel: 'msedge', headless: true})
const results = [], runtimeErrors = [], published = [], requests = [], seller = randomUUID()
let mode = 'success', latestListing
const pass = scenario => { results.push({scenario, passed: true}); console.log(`PASS ${scenario}`) }
function draftFor(body, source) {
  const category = dictionary.categories.find(c => c.id === body.category), sku = category.skus.find(s => s.id === body.skuId)
  const description = category.fields.map(f => `${f.label}：${f.options.filter(o => body.selections[f.id]?.includes(o.id)).map(o => o.label).join('、')}。`).join('\n')
  return {title: `${sku.label} 二手转让`, description, generationSource: source, label: source === 'AI' ? 'AI 文案' : '智能草稿'}
}
function quoteFor(body, source) {
  const small = body.skuId === 'laptop.air_m5.24.1024' || body.skuId === 'pad.ipad_pro_11_m5.16.1024.cellular'
  const prices = body.category === 'phone' ? [420000, 410000, 430000] : body.category === 'pad' ? [640000, 630000, 650000] : [700000, 680000, 720000]
  return {generationSource: source, explanation: small ? '同配置近期成交记录较少，建议结合成色自主定价。' : '近 90 天同款同成色成交参考中位价 ¥4,200（常见区间 ¥4,100～¥4,300）。', quote: {count: small ? 2 : 5, medianFen: small ? null : prices[0],
    q25Fen: small ? null : prices[1], q75Fen: small ? null : prices[2], asOf: '2026-12-06', sampleVersion: '2026.12.06-v1', source: 'SIMULATED'}}
}
try {
  const context = await browser.newContext({viewport: {width: 1440, height: 1100}})
  await context.addInitScript(({seller}) => sessionStorage.setItem('idle-session', JSON.stringify({accessToken: 'fixed-browser-fake-token', expiresAt: Date.now()+3600000, user: {id: seller, username: 'fixed_ui_mock'}})), {seller})
  const page = await context.newPage(); page.on('pageerror', e => runtimeErrors.push(e.message))
  await page.route('**/api/**', async route => {
    const request = route.request(), url = new URL(request.url()), path = url.pathname
    const body = request.method() === 'POST' ? request.postDataJSON() : null
    requests.push(path)
    const send = (json, status = 200) => route.fulfill({status, contentType: 'application/json; charset=utf-8', body: JSON.stringify(json)})
    if (path === '/api/trade/catalog') { const c = dictionary.categories.find(c => c.id === url.searchParams.get('category')); return send({...c, category: c.id, version: dictionary.version}) }
    if (path === '/api/ai/drafts' || path === '/api/ai/quotes') {
      const currentMode = mode
      if (currentMode === 'down') return send({message: 'AI service is stopped'}, 502)
      if (currentMode === 'slow') await new Promise(resolve => setTimeout(resolve, 500))
      return send(path.endsWith('drafts') ? draftFor(body, 'AI') : quoteFor(body, 'AI_TOOL'))
    }
    if (path === '/api/ai/advisor') {
      if (mode === 'down') return send({code: 'AI_UNAVAILABLE', message: 'AI 服务暂时不可用'}, 503)
      return send({
        reply: '已检索当前在售商品并比对模拟行情，首推这台低于行情的近新 iPhone 17。',
        recommendations: [{
          listingId: latestListing.listingId,
          category: 'phone',
          title: latestListing.title || 'iPhone 17 · 8 GB / 256 GB 二手转让',
          priceFen: latestListing.priceFen || 428800,
          medianFen: 460000,
          q25Fen: 450000,
          q75Fen: 470000,
          sampleCount: 5,
          valueVerdict: '超值捡漏',
          valueBadge: '低于行情 ¥312 · 超值捡漏',
          reason: '挂牌价明显低于同条件模拟中位价，建议核验边框与维修记录。',
          riskAlerts: ['已披露瑕疵：边框磕碰', '未核实项：维修情况：未知（务必现场复测）'],
          inspectionChecklist: ['核对序列号并查验爱思报告', '重点检查边框磕碰位置', '确认退出云账号关闭查找']
        }],
        followUpQuestions: ['只看无明显瑕疵的近新手机'],
        generationSource: 'AI_AGENT',
        label: 'AI 选机顾问',
        reason: null,
        requestId: randomUUID(),
        model: 'fixed-browser-mock',
        promptVersion: 'buyer-advisor-agent-v1',
        trace: [
          {tool: 'get_catalog_summary', summary: '已获取目录概览（3 品类）', status: 'OK', elapsedMs: 4},
          {tool: 'search_active_listings', summary: '检索在售商品（品类=手机）→ 命中 1 件', status: 'OK', elapsedMs: 6},
          {tool: 'get_mock_quote', summary: '比价 phone.iphone17.8.256 → 5 条模拟样本，中位价 ¥4,600', status: 'OK', elapsedMs: 5}
        ]
      })
    }
    if (path === '/api/trade/drafts/template') return send(draftFor(body, 'TEMPLATE'))
    if (path === '/api/trade/quotes') return send(quoteFor(body, 'STATISTICS'))
    if (path === '/api/trade/listings' && request.method() === 'POST') { published.push(body); latestListing = {...body, listingId: randomUUID(), sellerId: seller, status: 'ON_SALE', optionLabels: {}}; return send({listingId: latestListing.listingId}, 201) }
    if (path === '/api/trade/listings') return send({items: []})
    if (path.startsWith('/api/trade/listings/')) return send(latestListing)
    return send({valid: true, errors: []})
  })
  async function fill(skuId, extras = {}) {
    const c = dictionary.categories.find(c => skuId.startsWith(`${c.id}.`)), sku = c.skus.find(s => s.id === skuId)
    await page.locator(`select[id="${c.id}.brand"]`).waitFor()
    for (const f of c.fields) {
      if (f.kind === 'configuration') await page.locator(`select[id="${f.id}"]`).selectOption(sku.configuration[f.id])
      else await page.locator(`input[value="${extras[f.id] || f.options[0].id}"]`).check()
    }
  }
  await page.goto(`${base}/#publish`); await page.locator('select[id="phone.brand"]').waitFor()
  await page.getByTestId('ai-quote').click(); await page.getByTestId('validation-result').waitFor()
  assert.equal(requests.filter(p => p.startsWith('/api/ai')).length, 0); pass('missing options are requested before any AI call')
  await fill('phone.iphone17.8.256', {'phone.repair': 'phone.repair.unknown', 'phone.defects': 'phone.defects.frame_dent', 'phone.accessories': 'phone.accessories.cable'})
  await page.locator('#listing-title').fill('卖家自己的标题'); await page.locator('#listing-price').fill('3950')
  await page.getByTestId('ai-draft').click(); await page.getByTestId('draft-card').waitFor()
  assert.match(await page.getByTestId('draft-card').innerText(), /AI 文案[\s\S]*边框磕碰[\s\S]*数据线/)
  assert.match(await page.getByTestId('draft-card').innerText(), /维修情况：未知/)
  assert.equal(await page.locator('#listing-title').inputValue(), '卖家自己的标题'); assert.equal(published.length, 0)
  await page.getByTestId('apply-draft').click(); pass('AI draft preserves unknown, defects and accessories; seller explicitly adopts it')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('quote-card').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /近期行情参考[\s\S]*4,200[\s\S]*4,100[\s\S]*4,300[\s\S]*5 条/)
  assert.equal(await page.locator('#listing-price').inputValue(), '3950')
  await page.getByTestId('apply-quote').click(); assert.equal(await page.locator('#listing-price').inputValue(), '4200')
  await page.getByTestId('confirm-price').check(); await page.locator('#listing-price').fill('4399')
  assert.equal(await page.getByTestId('confirm-price').isChecked(), false)
  await page.getByTestId('publish-submit').click(); assert.equal(published.length, 0)
  await page.getByTestId('confirm-price').check(); await page.getByTestId('publish-submit').click(); await page.getByTestId('listing-detail').waitFor()
  assert.equal(published[0].priceFen, 439900); pass('phone price card uses simulated statistics; manual price and final seller confirmation control publication')
  await page.getByTestId('nav-publish').click(); await page.getByTestId('category-laptop').click(); await fill('laptop.air_m5.16.512')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('quote-card').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /7,000[\s\S]*6,800[\s\S]*7,200/)
  await fill('laptop.air_m5.24.1024'); await page.locator('#listing-price').fill('8599')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('insufficient-samples').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /2 条/); assert.equal(await page.getByTestId('apply-quote').count(), 0)
  assert.equal(await page.locator('#listing-price').inputValue(), '8599'); pass('laptop configuration changes isolate the two-sample case and leave all reference prices empty')
  await page.getByTestId('category-pad').click(); await fill('pad.ipad_pro_11_m5.12.256.wifi')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('quote-card').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /6,400[\s\S]*6,300[\s\S]*6,500[\s\S]*5 条/)
  await fill('pad.ipad_pro_11_m5.16.1024.cellular'); await page.locator('#listing-price').fill('9999')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('insufficient-samples').waitFor()
  assert.match(await page.getByTestId('quote-card').innerText(), /2 条/); assert.equal(await page.getByTestId('apply-quote').count(), 0)
  pass('pad quotes show 5-sample reference price and hide adoption on 2-sample configuration')
  await page.getByTestId('category-phone').click(); await fill('phone.iphone17.8.256'); mode = 'slow'
  const pending = page.waitForResponse(r => r.url().endsWith('/api/ai/drafts'))
  await page.getByTestId('ai-draft').click(); assert.equal(await page.getByTestId('publish-submit').isDisabled(), false)
  await page.getByTestId('category-laptop').click(); await pending
  await page.waitForFunction(() => !document.querySelector('[data-testid="ai-draft"]')?.disabled)
  assert.equal(await page.getByTestId('draft-card').count(), 0); pass('late AI responses cannot overwrite changed selections; AI requests do not block manual publishing')
  mode = 'down'; await page.getByTestId('category-phone').click()
  await fill('phone.iphone17.8.256', {'phone.repair': 'phone.repair.unknown', 'phone.defects': 'phone.defects.frame_dent', 'phone.accessories': 'phone.accessories.cable'})
  await page.getByTestId('ai-draft').click(); await page.getByTestId('draft-card').filter({hasText: '智能草稿'}).waitFor()
  await page.getByTestId('apply-draft').click(); await page.locator('#listing-price').fill('4288')
  await page.getByTestId('ai-quote').click(); await page.getByTestId('quote-card').filter({hasText: '行情统计'}).waitFor()
  assert.equal(await page.locator('#listing-price').inputValue(), '4288'); assert.ok(requests.includes('/api/trade/drafts/template')); assert.ok(requests.includes('/api/trade/quotes'))
  await page.setViewportSize({width: 390, height: 844}); assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  await page.getByTestId('confirm-price').check(); await page.getByTestId('publish-submit').click(); await page.getByTestId('listing-detail').waitFor()
  assert.equal(published[1].priceFen, 428800); pass('when AI returns 502, trade template and direct quote remain available and manual publication succeeds on mobile')
  await page.keyboard.press('Escape')
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  await page.getByTestId('open-advisor').click(); await page.getByTestId('advisor-drawer').waitFor()
  assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= innerWidth), true)
  await page.getByTestId('advisor-preset-0').click(); await page.getByTestId('advisor-offline').waitFor()
  assert.match(await page.getByTestId('advisor-offline').innerText(), /AI 选机顾问暂时繁忙/)
  pass('advisor drawer degrades gracefully on 503 and maintains zero horizontal overflow on 390x844 mobile')
  mode = 'success'; await page.setViewportSize({width: 1440, height: 1100})
  await page.getByTestId('advisor-preset-0').click(); await page.getByTestId('advisor-rec-card').waitFor()
  assert.match(await page.getByTestId('advisor-rec-card').innerText(), /低于行情 ¥312/)
  assert.equal(await page.getByTestId('advisor-trace').count(), 1)
  await page.getByTestId('advisor-open-listing').click(); await page.getByTestId('listing-detail').waitFor()
  assert.equal(await page.getByTestId('advisor-drawer').count(), 0)
  pass('advisor drawer renders grounded recommendation card, checklist, trace and jumps cleanly into listing detail drawer')
  assert.deepEqual(runtimeErrors, []); pass('no browser JavaScript errors')
  const evidence = fileURLToPath(new URL('../docs/evidence/local/', import.meta.url)); mkdirSync(evidence, {recursive: true})
  writeFileSync(resolve(evidence, 'browser-stage45.json'), JSON.stringify({model: 'fixed browser API double', browser: await browser.version(), screenshots: 'manual only', results}, null, 2)+'\n')
  console.log(`All ${results.length} stage 4-5 browser checks passed.`)
} finally { await browser.close(); await new Promise(resolve => server.close(resolve)) }
