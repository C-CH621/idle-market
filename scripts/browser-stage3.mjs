// Three isolated local Edge sessions; DOM assertions only. Screenshots and recording remain manual.
import { createRequire } from 'node:module'
import { readFileSync, writeFileSync } from 'node:fs'
import assert from 'node:assert/strict'
import { randomUUID } from 'node:crypto'
const require = createRequire(new URL('../web/package.json', import.meta.url))
const { chromium } = require('playwright')
const source = JSON.parse(readFileSync(new URL('../data/catalog.json', import.meta.url)))
const base = process.env.BASE_URL || 'http://127.0.0.1:8080'
const browser = await chromium.launch({channel: 'msedge', headless: true})
const results = [], runtimeErrors = [], pages = {}
const suffix = randomUUID().replaceAll('-', '').slice(0, 10)
const password = `Local-demo-${randomUUID()}`
const pass = name => { results.push({scenario: name, passed: true}); console.log(`PASS ${name}`) }
let phone, laptop, pad, phoneOrder, cancelledOrder, newOrder
try {
  for (const role of ['seller', 'buyera', 'buyerb']) {
    const context = await browser.newContext({viewport: {width: 1440, height: 1100}})
    const page = await context.newPage(); pages[role] = page
    page.on('pageerror', error => runtimeErrors.push(error.message))
    await page.goto(base)
    await page.getByTestId('nav-login').click(); await page.getByTestId('auth-switch').click()
    await page.locator('#username').fill(`ui_${suffix}_${role}`); await page.locator('#password').fill(password)
    await page.getByTestId('auth-submit').click()
    await page.getByTestId('current-user').filter({hasText: `ui_${suffix}_${role}`}).waitFor()
    pass(`${role} registers and logs in through the UI`)
  }
  async function publish(categoryId, title, yuan) {
    const page = pages.seller
    await page.getByTestId('nav-publish').click()
    if (categoryId !== 'phone') await page.getByTestId(`category-${categoryId}`).click()
    const category = source.categories.find(c => c.id === categoryId), sku = category.skus[0]
    await page.locator(`select[id="${categoryId}.brand"]`).waitFor()
    for (const field of category.fields) {
      if (field.kind === 'configuration') await page.locator(`select[id="${field.id}"]`).selectOption(sku.configuration[field.id])
      else await page.locator(`input[value="${field.options[0].id}"]`).check()
    }
    await page.locator('#listing-title').fill(title)
    await page.locator('#listing-description').fill('本机 UI 端到端验收，选项与价格已确认。')
    await page.locator('#listing-price').fill(yuan); await page.getByTestId('confirm-price').check()
    const [response] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/api/trade/listings') && r.request().method() === 'POST'), page.getByTestId('publish-submit').click()])
    assert.equal(response.status(), 201, await response.text())
    const {listingId} = await response.json(); await page.getByTestId('listing-detail').filter({hasText: listingId}).waitFor()
    assert.equal(await page.getByTestId('buy-submit').isDisabled(), true)
    pass(`seller publishes ${categoryId} and cannot buy their own listing`)
    return listingId
  }
  async function findAndBuy(page, title, listingId) {
    await page.getByTestId('nav-browse').click()
    await page.getByRole('textbox', {name: '搜索关键字'}).fill(title)
    await page.getByTestId('search-submit').click()
    await page.waitForFunction(() => !document.querySelector('[data-testid="search-submit"]')?.disabled)
    if (await page.locator(`[data-listing-id="${listingId}"]`).count() === 0) {
      console.log('Search page:', await page.locator('main').innerText())
      console.log('Browser errors:', runtimeErrors)
    }
    await page.locator(`[data-listing-id="${listingId}"]`).getByRole('button', {name: '查看详情'}).click()
    await page.getByTestId('listing-detail').filter({hasText: listingId}).waitFor()
    const [response] = await Promise.all([page.waitForResponse(r => r.url().endsWith('/api/trade/orders') && r.request().method() === 'POST'), page.getByTestId('buy-submit').click()])
    assert.equal(response.status(), 201, await response.text())
    const {orderId} = await response.json(); await page.locator(`[data-order-id="${orderId}"]`).waitFor()
    return orderId
  }
  async function change(page, orderId, action, expectedLabel) {
    const [response] = await Promise.all([page.waitForResponse(r => r.url().endsWith(`/api/trade/orders/${orderId}/${action}`)), page.locator(`[data-order-id="${orderId}"]`).getByTestId(`order-${action}`).click()])
    assert.equal(response.status(), 200, await response.text())
    await page.locator(`[data-order-id="${orderId}"] .status-badge`).filter({hasText: expectedLabel}).waitFor()
    assert.equal(await page.locator(`[data-order-id="${orderId}"] .order-actions`).count(), 0)
  }
  const phoneTitle = `UI手机_${suffix}`
  phone = await publish('phone', phoneTitle, '4600.29')
  phoneOrder = await findAndBuy(pages.buyera, phoneTitle, phone)
  pass('buyer A searches phone and places order')
  await pages.buyera.reload(); await pages.buyera.locator(`[data-order-id="${phoneOrder}"]`).waitFor()
  pass('refresh preserves login and pending order')
  await change(pages.buyera, phoneOrder, 'complete', '已完成')
  assert.equal((await (await pages.seller.request.get(`${base}/api/trade/listings/${phone}`)).json()).status, 'SOLD')
  pass('buyer A completes phone order; listing becomes SOLD and actions disappear')
  const laptopTitle = `UI笔记本_${suffix}`
  laptop = await publish('laptop', laptopTitle, '7000.00')
  cancelledOrder = await findAndBuy(pages.buyera, laptopTitle, laptop)
  await change(pages.buyera, cancelledOrder, 'cancel', '已取消')
  assert.equal((await (await pages.seller.request.get(`${base}/api/trade/listings/${laptop}`)).json()).status, 'ON_SALE')
  pass('buyer A cancels laptop order and listing returns ON_SALE')
  newOrder = await findAndBuy(pages.buyerb, laptopTitle, laptop)
  assert.notEqual(newOrder, cancelledOrder)
  pass('buyer B buys released laptop with a new order ID')
  await change(pages.buyerb, newOrder, 'complete', '已完成')
  pass('buyer B can confirm the repurchased laptop')
  const padTitle = `UI平板_${suffix}`
  pad = await publish('pad', padTitle, '6400.00')
  await pages.buyera.getByTestId('nav-browse').click()
  await pages.buyera.locator('select[aria-label="搜索品类"]').selectOption('pad')
  await pages.buyera.getByRole('textbox', {name: '搜索关键字'}).fill(padTitle)
  await pages.buyera.getByTestId('search-submit').click()
  await pages.buyera.waitForFunction(() => !document.querySelector('[data-testid="search-submit"]')?.disabled)
  await pages.buyera.locator(`[data-listing-id="${pad}"]`).waitFor()
  pass('buyer A filters browse list by pad category and finds published pad')
  await pages.seller.getByTestId('nav-orders').click()
  await pages.seller.locator(`[data-order-id="${cancelledOrder}"]`).waitFor()
  await pages.seller.locator(`[data-order-id="${newOrder}"]`).waitFor()
  assert.equal(await pages.seller.getByTestId('order-complete').count(), 0)
  assert.match(await pages.seller.getByTestId('current-user').innerText(), /seller/)
  pass('seller sees both historical and new orders; account sessions stay isolated')
  for (const view of ['orders', 'browse', 'publish']) {
    await pages.seller.setViewportSize({width: 390, height: 844})
    await pages.seller.getByTestId(`nav-${view}`).click()
    if (view === 'publish') await pages.seller.locator('select[id="phone.brand"]').waitFor()
    assert.equal(await pages.seller.evaluate(() => document.documentElement.scrollWidth <= window.innerWidth), true, `${view} overflows mobile viewport`)
  }
  pass('orders, search and publish pages fit a mobile viewport')
  await pages.buyera.getByTestId('logout').click(); await pages.buyera.getByTestId('nav-login').waitFor()
  pass('logout clears the current login')
  assert.deepEqual(runtimeErrors, []); pass('no browser JavaScript errors')
  writeFileSync(new URL('../docs/evidence/local/browser-stage3.json', import.meta.url), JSON.stringify({browser: await browser.version(), screenshots: 'manual only', results,
    phone: {listingId: phone, orderId: phoneOrder, status: 'SOLD'}, laptop: {listingId: laptop, cancelledOrderId: cancelledOrder, newOrderId: newOrder, status: 'SOLD'}, pad: {listingId: pad, status: 'ON_SALE'}}, null, 2) + '\n')
  console.log(`All ${results.length} stage 3 browser checks passed.`)
} finally { await browser.close() }
