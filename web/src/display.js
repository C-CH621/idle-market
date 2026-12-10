import { money, yuanToFen } from './market.js'
import { referenceYuan } from './assistance.js'

export function splitMoney(fen) {
  const formatted = money(fen)
  const dot = formatted.indexOf('.')
  if (dot === -1) return { whole: formatted, decimal: '' }
  return { whole: formatted.slice(0, dot), decimal: formatted.slice(dot) }
}

export function categoryLabel(category) {
  if (category === 'phone') return '手机'
  if (category === 'laptop') return '笔记本'
  if (category === 'pad') return '平板'
  return category || '数码'
}

export function isDefectField(fieldId, field) {
  return Boolean((fieldId && fieldId.endsWith('.defects')) || field?.label === '瑕疵')
}

export function hasActualDefect(fieldId, field) {
  if (!isDefectField(fieldId, field)) return false
  const opts = field?.options || []
  return opts.some(o => o && !String(o.id || '').endsWith('.none') && o.label !== '未发现明显瑕疵')
}

export function extractConditionBadge(item) {
  const labels = item?.optionLabels
  if (!labels || typeof labels !== 'object' || !item?.category) return ''
  return labels[`${item.category}.condition`]?.options?.[0]?.label || ''
}

export function extractModelBadge(item) {
  const labels = item?.optionLabels
  if (!labels || typeof labels !== 'object' || !item?.category) return ''
  return labels[`${item.category}.model`]?.options?.[0]?.label || ''
}

export function extractCardSpecs(item) {
  const labels = item?.optionLabels
  if (!labels || typeof labels !== 'object' || !Object.keys(labels).length) return []

  const chips = []
  const getOpts = key => (Array.isArray(labels[key]?.options) ? labels[key].options : [])
  const pushConditionAndDefects = cat => {
    const condition = getOpts(`${cat}.condition`)[0]
    if (condition?.label) {
      chips.push({ text: condition.label, tone: condition.id === `${cat}.condition.like_new` ? 'good' : 'neutral' })
    }
    const defects = getOpts(`${cat}.defects`)
    if (defects.length) {
      const actual = defects.filter(o => !String(o.id || '').endsWith('.none') && o.label !== '未发现明显瑕疵')
      if (actual.length) {
        chips.push({
          text: actual.length > 1 ? `${actual[0].label} +${actual.length - 1}` : actual[0].label,
          tone: 'warn'
        })
      } else {
        chips.push({ text: '无明显瑕疵', tone: 'good' })
      }
    }
  }

  if (item.category === 'phone') {
    const ram = getOpts('phone.ram')[0]?.label
    const storage = getOpts('phone.storage')[0]?.label
    if (ram && storage) chips.push({ text: `${ram} / ${storage}`, tone: 'neutral' })
    else if (ram || storage) chips.push({ text: ram || storage, tone: 'neutral' })
    pushConditionAndDefects('phone')
  } else if (item.category === 'laptop') {
    const gpu = getOpts('laptop.gpu')[0]?.label
    const ram = getOpts('laptop.ram')[0]?.label
    const disk = getOpts('laptop.disk')[0]?.label
    if (gpu && /RTX/i.test(gpu) && ram) {
      chips.push({ text: `${gpu.replace(/^NVIDIA\s+/i, '')} / ${ram}`, tone: 'neutral' })
    } else if (ram && disk) {
      chips.push({ text: `${ram} / ${disk.replace(/\s*SSD$/i, '')}`, tone: 'neutral' })
    } else if (gpu || ram || disk) {
      chips.push({ text: gpu || ram || disk, tone: 'neutral' })
    }
    pushConditionAndDefects('laptop')
  } else if (item.category === 'pad') {
    const ram = getOpts('pad.ram')[0]?.label
    const storage = getOpts('pad.storage')[0]?.label
    const cpu = getOpts('pad.cpu')[0]?.label
    if (ram && storage) chips.push({ text: `${ram} / ${storage}`, tone: 'neutral' })
    else if (ram || storage || cpu) chips.push({ text: ram || storage || cpu, tone: 'neutral' })
    pushConditionAndDefects('pad')
  }

  return chips.slice(0, 3)
}

export function buildPriceScale(quote, sellerPriceInput) {
  if (!quote || quote.medianFen == null || quote.q25Fen == null || quote.q75Fen == null) return null

  const { q25Fen, medianFen, q75Fen } = quote
  const q25Yuan = referenceYuan(q25Fen)
  const medianYuan = referenceYuan(medianFen)
  const q75Yuan = referenceYuan(q75Fen)

  const iqr = Math.max(0, q75Fen - q25Fen)
  const pad = iqr > 0 ? Math.max(Math.round(iqr * 0.9), 5000) : Math.max(Math.round(medianFen * 0.18), 10000)
  const domainMin = Math.max(0, q25Fen - pad)
  const domainMax = q75Fen + pad
  const span = Math.max(1, domainMax - domainMin)

  const toPct = fen => Math.max(3, Math.min(97, Number((((fen - domainMin) / span) * 100).toFixed(2))))

  let seller = null
  const raw = String(sellerPriceInput ?? '').trim()
  if (raw) {
    try {
      const sellerFen = yuanToFen(raw)
      const diffPct = medianFen > 0 ? Math.round(((sellerFen - medianFen) / medianFen) * 100) : 0
      let position = 'inside'
      let label = '位于参考区间内'
      if (sellerFen < q25Fen) {
        position = 'below'
        label = '低于参考区间'
      } else if (sellerFen > q75Fen) {
        position = 'above'
        label = '高于参考区间'
      }
      seller = {
        fen: sellerFen,
        formatted: money(sellerFen),
        pct: toPct(sellerFen),
        position,
        label,
        diffPct
      }
    } catch {
      seller = null
    }
  }

  const q25Pct = toPct(q25Fen)
  const medianPct = toPct(medianFen)
  const q75Pct = toPct(q75Fen)

  return {
    q25Pct,
    medianPct,
    q75Pct,
    bandLeft: q25Pct,
    bandWidth: Math.max(1.5, Number((q75Pct - q25Pct).toFixed(2))),
    q25Yuan,
    medianYuan,
    q75Yuan,
    seller
  }
}

export function toolDisplayName(tool) {
  const names = {
    get_catalog_summary: '商品目录概览',
    search_active_listings: '在售商品检索',
    get_mock_quote: '行情数据统计',
    get_price_factors: '成色瑕疵折价因子',
    get_active_market_comp: '同款在售竞品',
    get_facts: '商品事实核验'
  }
  return names[tool] || tool || '只读工具'
}

export function auditLevelLabel(level) {
  if (level === 'PASS') return '通过'
  if (level === 'WARN') return '待修正'
  return '提示'
}

export function summarizePriceInsights(quoteCard) {
  if (!quoteCard) {
    return { strategies: [], discount: null, comp: null, trace: [] }
  }
  const quote = quoteCard.quote
  const hasPrice = quote && quote.medianFen != null && quote.q25Fen != null && quote.q75Fen != null
  const strategy = quoteCard.strategy
  const quickFen = strategy?.quickSellFen ?? (hasPrice ? quote.q25Fen : null)
  const balancedFen = strategy?.balancedFen ?? (hasPrice ? quote.medianFen : null)
  const patientFen = strategy?.patientFen ?? (hasPrice ? quote.q75Fen : null)

  const strategies = (hasPrice && quickFen != null && balancedFen != null && patientFen != null)
    ? [
        { key: 'quick', label: '急出', fen: quickFen, yuan: referenceYuan(quickFen), recommended: false },
        { key: 'balanced', label: '稳妥', fen: balancedFen, yuan: referenceYuan(balancedFen), recommended: true },
        { key: 'patient', label: '慢出', fen: patientFen, yuan: referenceYuan(patientFen), recommended: false }
      ]
    : []

  let discount = null
  const baselineFen = quoteCard.factors?.baselineMedianFen
  if (hasPrice && baselineFen != null) {
    const deltaFen = quote.medianFen - baselineFen
    if (deltaFen < 0) {
      discount = {
        label: '较无瑕疵近新基准折价',
        value: `-¥${referenceYuan(-deltaFen).toLocaleString('zh-CN')}`,
        tone: 'warn',
        deltaFen
      }
    } else if (deltaFen === 0) {
      discount = {
        label: '较无瑕疵近新基准折价',
        value: '持平（基准档）',
        tone: 'good',
        deltaFen: 0
      }
    } else {
      discount = {
        label: '较无瑕疵近新基准',
        value: `+¥${referenceYuan(deltaFen).toLocaleString('zh-CN')}`,
        tone: 'neutral',
        deltaFen
      }
    }
  }

  let comp = null
  if (quoteCard.marketComp != null) {
    const count = Number(quoteCard.marketComp.activeCount || 0)
    const minFen = quoteCard.marketComp.minPriceFen
    if (count > 0 && minFen != null) {
      comp = {
        label: '当前平台同款在售',
        value: `${count} 件（最低 ¥${referenceYuan(minFen).toLocaleString('zh-CN')}）`,
        tone: 'neutral',
        activeCount: count
      }
    } else {
      comp = {
        label: '当前平台同款在售',
        value: '0 件（暂无在售竞品）',
        tone: 'good',
        activeCount: 0
      }
    }
  }

  const trace = Array.isArray(quoteCard.trace) ? quoteCard.trace : []
  return { strategies, discount, comp, trace }
}
