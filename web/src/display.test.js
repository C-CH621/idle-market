import test from 'node:test'
import assert from 'node:assert/strict'
import {
  splitMoney,
  categoryLabel,
  extractConditionBadge,
  extractModelBadge,
  extractCardSpecs,
  hasActualDefect,
  buildPriceScale,
  summarizePriceInsights,
  toolDisplayName,
  auditLevelLabel
} from './display.js'

test('splitMoney separates formatted currency into whole and decimal parts', () => {
  assert.deepEqual(splitMoney(460029), { whole: '4,600', decimal: '.29' })
  assert.deepEqual(splitMoney(500), { whole: '5', decimal: '.00' })
})

test('categoryLabel and badges support phone, laptop and pad', () => {
  assert.equal(categoryLabel('phone'), '手机')
  assert.equal(categoryLabel('laptop'), '笔记本')
  assert.equal(categoryLabel('pad'), '平板')

  const padItem = {
    category: 'pad',
    optionLabels: {
      'pad.model': { label: '型号', options: [{ id: 'pad.model.ipad_pro_11_m5', label: 'iPad Pro 11 (M5)' }] },
      'pad.condition': { label: '成色', options: [{ id: 'pad.condition.like_new', label: '近新' }] }
    }
  }
  assert.equal(extractModelBadge(padItem), 'iPad Pro 11 (M5)')
  assert.equal(extractConditionBadge(padItem), '近新')
})

test('extractCardSpecs extracts phone, laptop and pad chips and handles empty optionLabels safely', () => {
  assert.deepEqual(extractCardSpecs({ category: 'phone', optionLabels: {} }), [])
  assert.deepEqual(extractCardSpecs({ category: 'laptop', optionLabels: null }), [])
  assert.deepEqual(extractCardSpecs({ category: 'pad', optionLabels: {} }), [])

  const phoneChips = extractCardSpecs({
    category: 'phone',
    optionLabels: {
      'phone.ram': { label: '运行内存', options: [{ id: 'phone.ram.12', label: '12 GB' }] },
      'phone.storage': { label: '存储容量', options: [{ id: 'phone.storage.256', label: '256 GB' }] },
      'phone.condition': { label: '成色', options: [{ id: 'phone.condition.like_new', label: '近新' }] },
      'phone.defects': {
        label: '瑕疵',
        options: [
          { id: 'phone.defects.frame_dent', label: '边框磕碰' },
          { id: 'phone.defects.screen_scratch', label: '屏幕划痕' }
        ]
      }
    }
  })
  assert.deepEqual(phoneChips, [
    { text: '12 GB / 256 GB', tone: 'neutral' },
    { text: '近新', tone: 'good' },
    { text: '边框磕碰 +1', tone: 'warn' }
  ])

  const laptopChips = extractCardSpecs({
    category: 'laptop',
    optionLabels: {
      'laptop.gpu': { label: '显卡', options: [{ id: 'laptop.gpu.apple_igpu', label: 'Apple 集成显卡' }] },
      'laptop.ram': { label: '内存', options: [{ id: 'laptop.ram.16', label: '16 GB' }] },
      'laptop.disk': { label: '硬盘', options: [{ id: 'laptop.disk.512', label: '512 GB SSD' }] },
      'laptop.condition': { label: '成色', options: [{ id: 'laptop.condition.light', label: '轻度使用' }] },
      'laptop.defects': { label: '瑕疵', options: [{ id: 'laptop.defects.none', label: '未发现明显瑕疵' }] }
    }
  })
  assert.deepEqual(laptopChips, [
    { text: '16 GB / 512 GB', tone: 'neutral' },
    { text: '轻度使用', tone: 'neutral' },
    { text: '无明显瑕疵', tone: 'good' }
  ])

  const gamingLaptopChips = extractCardSpecs({
    category: 'laptop',
    optionLabels: {
      'laptop.gpu': { label: '显卡', options: [{ id: 'laptop.gpu.rtx5070', label: 'NVIDIA RTX 5070' }] },
      'laptop.ram': { label: '内存', options: [{ id: 'laptop.ram.32', label: '32 GB' }] },
      'laptop.disk': { label: '硬盘', options: [{ id: 'laptop.disk.1024', label: '1 TB SSD' }] },
      'laptop.condition': { label: '成色', options: [{ id: 'laptop.condition.like_new', label: '近新' }] },
      'laptop.defects': { label: '瑕疵', options: [{ id: 'laptop.defects.none', label: '未发现明显瑕疵' }] }
    }
  })
  assert.deepEqual(gamingLaptopChips, [
    { text: 'RTX 5070 / 32 GB', tone: 'neutral' },
    { text: '近新', tone: 'good' },
    { text: '无明显瑕疵', tone: 'good' }
  ])

  const padChips = extractCardSpecs({
    category: 'pad',
    optionLabels: {
      'pad.ram': { label: '内存', options: [{ id: 'pad.ram.12', label: '12 GB' }] },
      'pad.storage': { label: '存储容量', options: [{ id: 'pad.storage.256', label: '256 GB' }] },
      'pad.condition': { label: '成色', options: [{ id: 'pad.condition.like_new', label: '近新' }] },
      'pad.defects': { label: '瑕疵', options: [{ id: 'pad.defects.bright_pixel', label: '屏幕亮点' }] }
    }
  })
  assert.deepEqual(padChips, [
    { text: '12 GB / 256 GB', tone: 'neutral' },
    { text: '近新', tone: 'good' },
    { text: '屏幕亮点', tone: 'warn' }
  ])
})

test('hasActualDefect distinguishes explicit defects from none across categories', () => {
  assert.equal(hasActualDefect('phone.defects', { options: [{ id: 'phone.defects.none', label: '未发现明显瑕疵' }] }), false)
  assert.equal(hasActualDefect('phone.defects', { options: [{ id: 'phone.defects.frame_dent', label: '边框磕碰' }] }), true)
  assert.equal(hasActualDefect('pad.defects', { options: [{ id: 'pad.defects.bright_pixel', label: '屏幕亮点' }] }), true)
  assert.equal(hasActualDefect('phone.condition', { options: [{ id: 'phone.condition.light', label: '轻度使用' }] }), false)
})

test('buildPriceScale computes positions in Fen and classifies seller price accurately', () => {
  assert.equal(buildPriceScale({ medianFen: null, q25Fen: null, q75Fen: null }, '4600'), null)

  const quote = { q25Fen: 450000, medianFen: 460000, q75Fen: 470000 }
  const inside = buildPriceScale(quote, '4620')
  assert.equal(inside.seller.position, 'inside')
  assert.equal(inside.seller.label, '位于参考区间内')
  assert.ok(inside.q25Pct < inside.medianPct && inside.medianPct < inside.q75Pct)

  const above = buildPriceScale(quote, '4950.50')
  assert.equal(above.seller.position, 'above')
  assert.equal(above.seller.fen, 495050)

  const below = buildPriceScale(quote, '4200')
  assert.equal(below.seller.position, 'below')

  const invalid = buildPriceScale(quote, 'abc')
  assert.equal(invalid.seller, null)
})

test('summarizePriceInsights computes strategy capsules, baseline discount, market comp and trace', () => {
  const card = {
    quote: { count: 5, q25Fen: 410000, medianFen: 420000, q75Fen: 430000 },
    strategy: { quickSellFen: 410000, balancedFen: 420000, patientFen: 430000 },
    factors: { baselineMedianFen: 460000, conditionLadder: [], defectLadder: [] },
    marketComp: { activeCount: 3, minPriceFen: 415000, medianPriceFen: 425000, maxPriceFen: 445000 },
    trace: [{ tool: 'get_mock_quote', summary: '匹配 5 条', status: 'OK', elapsedMs: 12 }]
  }
  const insights = summarizePriceInsights(card)
  assert.equal(insights.strategies.length, 3)
  assert.deepEqual(insights.strategies.map(s => [s.key, s.yuan]), [['quick', 4100], ['balanced', 4200], ['patient', 4300]])
  assert.equal(insights.discount.value, '-¥400')
  assert.equal(insights.discount.tone, 'warn')
  assert.equal(insights.comp.value, '3 件（最低 ¥4,150）')
  assert.equal(insights.trace.length, 1)

  const emptyComp = summarizePriceInsights({
    quote: { count: 2, q25Fen: null, medianFen: null, q75Fen: null },
    marketComp: { activeCount: 0, minPriceFen: null }
  })
  assert.deepEqual(emptyComp.strategies, [])
  assert.equal(emptyComp.discount, null)
  assert.equal(emptyComp.comp.value, '0 件（暂无在售竞品）')

  assert.equal(toolDisplayName('get_price_factors'), '成色瑕疵折价因子')
  assert.equal(auditLevelLabel('PASS'), '通过')
  assert.equal(auditLevelLabel('WARN'), '待修正')
  assert.equal(auditLevelLabel('INFO'), '提示')
})
