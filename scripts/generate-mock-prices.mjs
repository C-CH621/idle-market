// Deterministic generator and verifier for data/mock-prices.csv.
// Source of truth for SKUs/conditions: data/catalog.json.
// Source of truth for snapshot metadata: data/mock-prices-metadata.json.
import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const root = new URL('../', import.meta.url)
const catalog = JSON.parse(readFileSync(new URL('data/catalog.json', root), 'utf8'))
const metadata = JSON.parse(readFileSync(new URL('data/mock-prices-metadata.json', root), 'utf8'))

const HEADER = 'sample_version,sample_id,category,sku,condition,defect_group,simulated_deal_date,price_fen'
const EXPECTED_VERSION = '2026.12.06-v1'
const EXPECTED_AS_OF = '2026-12-06'
const EXPECTED_SOURCE = 'SIMULATED'

if (metadata.sampleVersion !== EXPECTED_VERSION || metadata.asOf !== EXPECTED_AS_OF || metadata.source !== EXPECTED_SOURCE) {
  throw new Error(`Unexpected mock-prices-metadata.json: ${JSON.stringify(metadata)}`)
}

const DEFECT_GROUPS = ['NONE', 'COSMETIC', 'STRUCTURAL', 'FUNCTIONAL']
const CONDITION_FACTORS = {
  like_new: 1.00,
  light: 0.90,
  visible: 0.78
}
const DEFECT_FACTORS = {
  NONE: 1.00,
  COSMETIC: 0.94,
  STRUCTURAL: 0.87,
  FUNCTIONAL: 0.74
}
const SAMPLE_DATES = ['2026-12-06', '2026-11-30', '2026-11-01', '2026-10-01', '2026-09-08']
const MAX_PRICE_FEN = 100_000_000

// 2026 China secondhand digital market reference median prices (like_new + NONE) in RMB Fen (multiples of 1000 Fen = 10 Yuan).
const SKU_BASE_MEDIAN_FEN = {
  // Phone (26 SKUs)
  'phone.iphone17.8.256': 460000,
  'phone.iphone17.8.512': 530000,
  'phone.iphone18_pro.12.256': 760000,
  'phone.iphone18_pro.12.512': 850000,
  'phone.pixel10.12.256': 360000,
  'phone.pixel11.12.256': 480000,
  'phone.pixel11.16.512': 560000,
  'phone.mate80.12.256': 490000,
  'phone.mate80.12.512': 550000,
  'phone.pura80_pro.12.512': 570000,
  'phone.pura80_pro.16.1024': 650000,
  'phone.magic8.12.256': 350000,
  'phone.magic8_pro.16.512': 470000,
  'phone.magic8_pro.16.1024': 530000,
  'phone.xiaomi17.12.256': 370000,
  'phone.xiaomi17.16.512': 420000,
  'phone.xiaomi17_pro.16.512': 510000,
  'phone.xiaomi17_pro.16.1024': 570000,
  'phone.vivo_x300.12.256': 360000,
  'phone.vivo_x300.16.512': 410000,
  'phone.vivo_x300_pro.16.512': 500000,
  'phone.vivo_x300_pro.16.1024': 560000,
  'phone.find_x9.12.256': 350000,
  'phone.find_x9.16.512': 400000,
  'phone.find_x9_pro.16.512': 490000,
  'phone.find_x9_pro.16.1024': 550000,

  // Laptop (22 SKUs)
  'laptop.air_m5.16.512': 700000,
  'laptop.air_m5.24.1024': 860000,
  'laptop.pro14_m5pro.24.1024': 1280000,
  'laptop.pro14_m5pro.32.2048': 1560000,
  'laptop.thinkpad_x1.32.1024': 980000,
  'laptop.thinkpad_x1.32.2048': 1120000,
  'laptop.y7000p.16.1024.5060': 680000,
  'laptop.y7000p.32.1024.5070': 880000,
  'laptop.xiaoxin_pro14.16.512': 420000,
  'laptop.xiaoxin_pro14.32.1024': 510000,
  'laptop.rog_strix.16.1024.5060': 840000,
  'laptop.rog_strix.32.2048.5070': 1060000,
  'laptop.tianxuan7.16.1024.5060': 640000,
  'laptop.tianxuan7.32.1024.5070': 800000,
  'laptop.omen_pro16.16.1024.5060': 620000,
  'laptop.omen_pro16.32.1024.5070': 790000,
  'laptop.zhan66.16.512': 360000,
  'laptop.zhan66.32.1024': 440000,
  'laptop.xps14.16.512': 820000,
  'laptop.xps14.32.1024.5060': 1080000,
  'laptop.alienware16.32.1024.5070': 1380000,
  'laptop.alienware16.64.2048.5080': 1960000,

  // Pad (12 SKUs)
  'pad.ipad_pro_11_m5.12.256.wifi': 640000,
  'pad.ipad_pro_11_m5.16.1024.cellular': 1000000,
  'pad.ipad_pro_13_m5.12.512.wifi': 860000,
  'pad.ipad_pro_13_m5.16.1024.cellular': 1180000,
  'pad.ipad_air_11_m4.8.128.wifi': 330000,
  'pad.ipad_air_11_m4.8.256.cellular': 450000,
  'pad.matepad_pro_max.12.512.wifi': 430000,
  'pad.matepad_pro_max.16.1024.cellular': 560000,
  'pad.matepad_pro_12_2.12.256.wifi': 320000,
  'pad.matepad_pro_12_2.12.512.wifi': 370000,
  'pad.matepad_air.8.256.wifi': 210000,
  'pad.matepad_air.12.512.wifi': 260000
}

// Preserved regression baseline combinations (exact sample_id, date, and price_fen).
const PRESERVED_BASELINES = new Map([
  ['phone.iphone17.8.256|phone.condition.like_new|NONE', [
    { id: 'phone-001', date: '2026-12-06', priceFen: 440000 },
    { id: 'phone-002', date: '2026-11-30', priceFen: 450000 },
    { id: 'phone-003', date: '2026-11-01', priceFen: 460000 },
    { id: 'phone-004', date: '2026-10-01', priceFen: 470000 },
    { id: 'phone-005', date: '2026-09-08', priceFen: 480000 }
  ]],
  ['phone.iphone17.8.256|phone.condition.like_new|STRUCTURAL', [
    { id: 'phone-dent-001', date: '2026-12-06', priceFen: 400000 },
    { id: 'phone-dent-002', date: '2026-11-30', priceFen: 410000 },
    { id: 'phone-dent-003', date: '2026-11-01', priceFen: 420000 },
    { id: 'phone-dent-004', date: '2026-10-01', priceFen: 430000 },
    { id: 'phone-dent-005', date: '2026-09-08', priceFen: 440000 }
  ]],
  ['laptop.air_m5.16.512|laptop.condition.like_new|NONE', [
    { id: 'laptop-001', date: '2026-12-06', priceFen: 660000 },
    { id: 'laptop-002', date: '2026-11-30', priceFen: 680000 },
    { id: 'laptop-003', date: '2026-11-01', priceFen: 700000 },
    { id: 'laptop-004', date: '2026-10-01', priceFen: 720000 },
    { id: 'laptop-005', date: '2026-09-08', priceFen: 740000 }
  ]],
  ['laptop.air_m5.24.1024|laptop.condition.like_new|NONE', [
    { id: 'laptop-24g-001', date: '2026-12-06', priceFen: 840000 },
    { id: 'laptop-24g-002', date: '2026-11-01', priceFen: 880000 }
  ]],
  ['pad.ipad_pro_11_m5.12.256.wifi|pad.condition.like_new|NONE', [
    { id: 'pad-001', date: '2026-12-06', priceFen: 620000 },
    { id: 'pad-002', date: '2026-11-30', priceFen: 630000 },
    { id: 'pad-003', date: '2026-11-01', priceFen: 640000 },
    { id: 'pad-004', date: '2026-10-01', priceFen: 650000 },
    { id: 'pad-005', date: '2026-09-08', priceFen: 660000 }
  ]],
  ['pad.ipad_pro_11_m5.16.1024.cellular|pad.condition.like_new|NONE', [
    { id: 'pad-16g-001', date: '2026-12-06', priceFen: 980000 },
    { id: 'pad-16g-002', date: '2026-11-01', priceFen: 1020000 }
  ]]
])

const roundTo1000Fen = value => Math.round(value / 1000) * 1000
const parseUtcDay = dateStr => Date.parse(`${dateStr}T00:00:00Z`)
const asOfMs = parseUtcDay(metadata.asOf)
const windowStartMs = asOfMs - 89 * 86_400_000

const catalogSkuIds = new Set()
for (const category of catalog.categories) {
  for (const sku of category.skus) {
    catalogSkuIds.add(sku.id)
    if (!Object.hasOwn(SKU_BASE_MEDIAN_FEN, sku.id)) {
      throw new Error(`Missing base median price for catalog SKU: ${sku.id}`)
    }
    const base = SKU_BASE_MEDIAN_FEN[sku.id]
    if (!Number.isInteger(base) || base <= 0 || base % 1000 !== 0 || base > MAX_PRICE_FEN) {
      throw new Error(`Invalid base median price for ${sku.id}: ${base}`)
    }
  }
}
for (const skuId of Object.keys(SKU_BASE_MEDIAN_FEN)) {
  if (!catalogSkuIds.has(skuId)) {
    throw new Error(`Orphan base median price not in catalog.json: ${skuId}`)
  }
}

const rows = [HEADER]
const seenSampleIds = new Set()
const usedBaselines = new Set()
const comboMedians = new Map()
let totalCombos = 0
let pricedCombos = 0
let lowSampleCombos = 0

for (const category of catalog.categories) {
  const conditionField = category.fields.find(f => f.id === `${category.id}.condition`)
  if (!conditionField) throw new Error(`Missing condition field for category: ${category.id}`)
  const conditionIds = conditionField.options.map(o => o.id)

  for (const sku of category.skus) {
    const baseFen = SKU_BASE_MEDIAN_FEN[sku.id]
    for (const conditionId of conditionIds) {
      const condSuffix = conditionId.slice(conditionId.lastIndexOf('.') + 1)
      const condFactor = CONDITION_FACTORS[condSuffix]
      if (condFactor === undefined) throw new Error(`Unmapped condition factor: ${conditionId}`)

      for (const defectGroup of DEFECT_GROUPS) {
        const defectFactor = DEFECT_FACTORS[defectGroup]
        const comboKey = `${sku.id}|${conditionId}|${defectGroup}`
        totalCombos += 1

        let entries
        if (PRESERVED_BASELINES.has(comboKey)) {
          entries = PRESERVED_BASELINES.get(comboKey)
          usedBaselines.add(comboKey)
        } else {
          const medianFen = roundTo1000Fen(baseFen * condFactor * defectFactor)
          const stepFen = Math.max(1000, roundTo1000Fen(medianFen * 0.02))
          const prices = [
            medianFen - 2 * stepFen,
            medianFen - stepFen,
            medianFen,
            medianFen + stepFen,
            medianFen + 2 * stepFen
          ]
          const slug = sku.id.replaceAll('.', '-')
          entries = prices.map((priceFen, idx) => ({
            id: `sim-${slug}-${condSuffix}-${defectGroup.toLowerCase()}-0${idx + 1}`,
            date: SAMPLE_DATES[idx],
            priceFen
          }))
        }

        if (entries.length === 5) {
          pricedCombos += 1
          const sorted = entries.map(e => e.priceFen).sort((a, b) => a - b)
          if (!(sorted[1] < sorted[2] && sorted[2] < sorted[3])) {
            throw new Error(`Quartile strict inequality failed for ${comboKey}: ${sorted.join(',')}`)
          }
          comboMedians.set(comboKey, sorted[2])
        } else if (entries.length === 2) {
          lowSampleCombos += 1
        } else {
          throw new Error(`Unexpected sample count (${entries.length}) for ${comboKey}`)
        }

        for (const entry of entries) {
          if (seenSampleIds.has(entry.id)) throw new Error(`Duplicate sample_id: ${entry.id}`)
          seenSampleIds.add(entry.id)
          const dayMs = parseUtcDay(entry.date)
          if (Number.isNaN(dayMs) || dayMs < windowStartMs || dayMs > asOfMs) {
            throw new Error(`Sample date out of 89-day window for ${entry.id}: ${entry.date}`)
          }
          if (!Number.isInteger(entry.priceFen) || entry.priceFen <= 0 || entry.priceFen > MAX_PRICE_FEN || entry.priceFen % 1000 !== 0) {
            throw new Error(`Invalid priceFen for ${entry.id}: ${entry.priceFen}`)
          }
          rows.push(`${metadata.sampleVersion},${entry.id},${category.id},${sku.id},${conditionId},${defectGroup},${entry.date},${entry.priceFen}`)
        }
      }
    }

    // Verify strict monotonicity for this SKU across conditions and defect groups.
    const [likeNewId, lightId, visibleId] = [
      `${category.id}.condition.like_new`,
      `${category.id}.condition.light`,
      `${category.id}.condition.visible`
    ]
    for (const defectGroup of DEFECT_GROUPS) {
      const mLike = comboMedians.get(`${sku.id}|${likeNewId}|${defectGroup}`)
      const mLight = comboMedians.get(`${sku.id}|${lightId}|${defectGroup}`)
      const mVisible = comboMedians.get(`${sku.id}|${visibleId}|${defectGroup}`)
      if (mLike !== undefined && !(mLike > mLight)) {
        throw new Error(`Condition monotonicity failed (${sku.id} ${defectGroup}): like_new=${mLike} <= light=${mLight}`)
      }
      if (!(mLight > mVisible)) {
        throw new Error(`Condition monotonicity failed (${sku.id} ${defectGroup}): light=${mLight} <= visible=${mVisible}`)
      }
    }
    for (const conditionId of [likeNewId, lightId, visibleId]) {
      const medians = DEFECT_GROUPS.map(g => comboMedians.get(`${sku.id}|${conditionId}|${g}`))
      for (let i = 0; i < medians.length - 1; i += 1) {
        if (medians[i] !== undefined && medians[i + 1] !== undefined && !(medians[i] > medians[i + 1])) {
          throw new Error(`Defect monotonicity failed (${sku.id} ${conditionId}): ${DEFECT_GROUPS[i]}=${medians[i]} <= ${DEFECT_GROUPS[i + 1]}=${medians[i + 1]}`)
        }
      }
    }
  }
}

if (usedBaselines.size !== PRESERVED_BASELINES.size) {
  throw new Error(`Not all preserved baselines were matched (${usedBaselines.size}/${PRESERVED_BASELINES.size})`)
}
const totalRecords = rows.length - 1
if (totalCombos !== 720 || pricedCombos !== 718 || lowSampleCombos !== 2 || totalRecords !== 3594) {
  throw new Error(`Unexpected totals: combos=${totalCombos}, priced=${pricedCombos}, low=${lowSampleCombos}, records=${totalRecords}`)
}

const output = `${rows.join('\n')}\n`
const target = new URL('data/mock-prices.csv', root)

if (process.argv.includes('--check')) {
  const actualBuf = readFileSync(target)
  if (actualBuf.length >= 3 && actualBuf[0] === 0xef && actualBuf[1] === 0xbb && actualBuf[2] === 0xbf) {
    throw new Error('data/mock-prices.csv contains a UTF-8 BOM')
  }
  if (actualBuf.includes(0x0d)) {
    throw new Error('data/mock-prices.csv contains CRLF line endings')
  }
  if (actualBuf.toString('utf8') !== output) {
    throw new Error('data/mock-prices.csv is out of sync with scripts/generate-mock-prices.mjs. Re-run: node scripts/generate-mock-prices.mjs')
  }
  console.log(`Mock prices match: ${metadata.sampleVersion} (${totalRecords} records, ${pricedCombos} priced + ${lowSampleCombos} low-sample combos)`)
} else {
  writeFileSync(target, output, 'utf8')
  console.log(`Generated ${fileURLToPath(target)} (${totalRecords} records, ${rows.length} lines, ${Buffer.byteLength(output, 'utf8')} bytes)`)
}
