<script setup>
import { ref, computed, onMounted, onActivated, watch } from 'vue'
import DeviceArt from './DeviceArt.vue'
import { prepareJpeg } from './images.js'
import { availableOptions, changeSelection, makePayload, validateLocal, resolveSku } from './catalog.js'
import { api } from './api.js'
import { yuanToFen } from './market.js'
import { requestAssistance, referenceYuan, DRAFT_STYLES, draftStyleLabel } from './assistance.js'
import { buildPriceScale, categoryLabel, summarizePriceInsights, toolDisplayName, auditLevelLabel } from './display.js'

const props = defineProps({ session: Object })
const emit = defineEmits(['published', 'login', 'expired'])

const photos = ref([])
const photoBusy = ref(false)
const photoError = ref('')
const title = ref('')
const description = ref('')
const price = ref('')
const confirmed = ref(false)
const publishing = ref(false)
const category = ref('phone')
const catalog = ref(null)
const selections = ref({})
const errors = ref([])
const outcome = ref(null)
const loading = ref(false)
const validating = ref(false)
const failure = ref('')
const aiBusy = ref('')
const aiFailure = ref('')
const draftStyle = ref('objective')
const draft = ref(null)
const quoteCard = ref(null)
const auditResult = ref(null)

let loadNumber = 0
let validateNumber = 0
let selectionRevision = 0

watch([title, description, price], () => { confirmed.value = false }, { flush: 'sync' })

const chosenSku = computed(() => catalog.value && resolveSku(catalog.value, selections.value))
const filled = computed(() => catalog.value?.fields.filter(f => selections.value[f.id]?.length).length || 0)
const configFields = computed(() => catalog.value?.fields.filter(f => f.kind === 'configuration') || [])
const stateFields = computed(() => catalog.value?.fields.filter(f => f.kind === 'condition') || [])

const fieldErrors = id => errors.value.filter(e => e.field === id)
const options = field => availableOptions(catalog.value, selections.value, field)
const selected = (field, option) => selections.value[field.id]?.includes(option.id)

const priceScale = computed(() => buildPriceScale(quoteCard.value?.quote, price.value))
const priceInsights = computed(() => summarizePriceInsights(quoteCard.value))

function firstSelectedOption(fieldId) {
  const field = catalog.value?.fields.find(f => f.id === fieldId)
  const chosenId = selections.value[fieldId]?.[0]
  if (!field || !chosenId) return null
  return field.options.find(o => o.id === chosenId) || null
}

const liveConditionLabel = computed(() => firstSelectedOption(`${category.value}.condition`)?.label || '')

const liveModelLabel = computed(() => firstSelectedOption(`${category.value}.model`)?.label || '')

const liveSummaryChips = computed(() => {
  if (!catalog.value) return []
  const chips = []
  for (const field of catalog.value.fields) {
    const ids = selections.value[field.id] || []
    if (!ids.length) continue
    const chosenOptions = field.options.filter(o => ids.includes(o.id))
    if (!chosenOptions.length) continue

    const isDefect = field.id.endsWith('.defects')
    const isCondition = field.id.endsWith('.condition')

    if (isDefect) {
      const actual = chosenOptions.filter(o => !o.id.endsWith('.none') && o.label !== '未发现明显瑕疵')
      if (actual.length) {
        for (const item of actual) chips.push({ text: item.label, tone: 'warn' })
      } else {
        chips.push({ text: '无明显瑕疵', tone: 'good' })
      }
    } else if (isCondition) {
      const opt = chosenOptions[0]
      chips.push({ text: opt.label, tone: opt.id.endsWith('.like_new') ? 'good' : 'neutral' })
    } else {
      chips.push({ text: chosenOptions.map(o => o.label).join(' / '), tone: 'neutral' })
    }
  }
  return chips
})

async function load(id) {
  selectionRevision++
  aiBusy.value = ''
  validateNumber++
  validating.value = false
  draft.value = null
  quoteCard.value = null
  auditResult.value = null
  aiFailure.value = ''
  confirmed.value = false
  category.value = id
  selections.value = {}
  errors.value = []
  outcome.value = null
  failure.value = ''
  catalog.value = null
  loading.value = true
  const request = ++loadNumber
  try {
    const data = await api(`/api/trade/catalog?category=${encodeURIComponent(id)}`)
    if (request === loadNumber) catalog.value = data
  } catch (e) {
    if (request === loadNumber) failure.value = e.status ? '选项字典暂时无法加载，请重试。' : e.message
  } finally {
    if (request === loadNumber) loading.value = false
  }
}

function choose(field, id, checked = true) {
  selectionRevision++
  aiBusy.value = ''
  draft.value = null
  quoteCard.value = null
  auditResult.value = null
  aiFailure.value = ''
  confirmed.value = false
  selections.value = changeSelection(catalog.value, selections.value, field, id, checked)
  errors.value = []
  outcome.value = null
}

async function preparePhotos(event) {
  const input = event.target
  const files = Array.from(input.files)
  input.value = ''
  if (photos.value.length + files.length > 4) {
    photoError.value = '最多上传四张实拍图。'
    return
  }
  photoBusy.value = true
  photoError.value = ''
  try {
    const converted = []
    for (const file of files) converted.push(await prepareJpeg(file))
    photos.value.push(...converted)
    confirmed.value = false
  } catch (error) {
    photoError.value = error.message || '照片无法读取，请尝试另一张照片。'
  } finally {
    photoBusy.value = false
  }
}
function removePhoto(index) {
  photos.value.splice(index, 1)
  confirmed.value = false
}

async function assist(kind) {
  errors.value = validateLocal(catalog.value, makePayload(catalog.value, selections.value))
  if (errors.value.length) {
    outcome.value = { source: '前端校验', valid: false }
    return
  }
  if (!props.session) {
    emit('login')
    return
  }
  const revision = selectionRevision
  aiBusy.value = kind
  aiFailure.value = ''
  try {
    const basePayload = makePayload(catalog.value, selections.value)
    let payload = basePayload
    if (kind === 'drafts') {
      payload = { ...basePayload, style: draftStyle.value }
    } else if (kind === 'audit') {
      let priceFen = null
      const rawPrice = String(price.value ?? '').trim()
      if (rawPrice) {
        try { priceFen = yuanToFen(rawPrice) } catch { priceFen = null }
      }
      payload = {
        ...basePayload,
        title: title.value.trim(),
        description: description.value.trim(),
        priceFen
      }
    }
    const result = await requestAssistance(kind, payload, props.session.accessToken)
    if (revision !== selectionRevision) return
    if (kind === 'drafts') draft.value = result
    else if (kind === 'quotes') quoteCard.value = result
    else auditResult.value = result
  } catch (error) {
    if (revision !== selectionRevision) return
    aiFailure.value = `${error.message} 仍可手动填写并发布。`
    errors.value = error.data?.errors || []
    if (error.status === 401) emit('expired')
  } finally {
    if (revision === selectionRevision) aiBusy.value = ''
  }
}

function applyDraft() {
  title.value = draft.value.title
  description.value = draft.value.description
  confirmed.value = false
}

function applyStrategy(fen) {
  if (fen == null) return
  price.value = String(referenceYuan(fen))
  confirmed.value = false
}

function applyQuote() {
  applyStrategy(quoteCard.value?.quote?.medianFen)
}

async function validate(serverOnly = false) {
  errors.value = []
  outcome.value = null
  failure.value = ''
  const payload = makePayload(catalog.value, selections.value)
  if (!serverOnly) {
    errors.value = validateLocal(catalog.value, payload)
    if (errors.value.length) {
      outcome.value = { source: '前端校验', valid: false }
      return
    }
  }
  validating.value = true
  const request = loadNumber
  const currentValidate = ++validateNumber
  try {
    const data = await api('/api/trade/catalog/validate', { method: 'POST', body: payload })
    if (request !== loadNumber || currentValidate !== validateNumber) return
    errors.value = data.errors || []
    outcome.value = { source: '后端校验', valid: data.valid, status: 200, data }
  } catch (e) {
    if (request !== loadNumber || currentValidate !== validateNumber) return
    if (e.status === 422) {
      const data = e.data || {}
      errors.value = data.errors || []
      outcome.value = { source: '后端校验', valid: Boolean(data.valid), status: 422, data }
    } else {
      failure.value = e.status ? '后端校验暂时不可用，已保留当前选择。' : e.message
    }
  } finally {
    if (currentValidate === validateNumber) validating.value = false
  }
}

async function publish() {
  if (!props.session) {
    emit('login')
    return
  }
  errors.value = validateLocal(catalog.value, makePayload(catalog.value, selections.value))
  if (errors.value.length) {
    outcome.value = { source: '前端校验', valid: false }
    return
  }
  failure.value = ''
  let priceFen
  try {
    priceFen = yuanToFen(price.value)
  } catch (error) {
    failure.value = error.message
    return
  }
  if (!title.value.trim() || !description.value.trim() || !confirmed.value) {
    failure.value = '请填写标题、详情，并确认发布售价。'
    return
  }
  publishing.value = true
  try {
    const data = await api('/api/trade/listings', {
      method: 'POST',
      token: props.session.accessToken,
      body: {
        ...makePayload(catalog.value, selections.value),
        title: title.value.trim(),
        description: description.value.trim(),
        priceFen,
        photos: photos.value.map(photo => photo.split(',')[1])
      }
    })
    const publishedCategory = category.value
    const publishedTitle = title.value.trim()
    photos.value = []
    photoError.value = ''
    title.value = ''
    description.value = ''
    price.value = ''
    confirmed.value = false
    draft.value = null
    quoteCard.value = null
    auditResult.value = null
    aiFailure.value = ''
    aiBusy.value = ''
    load('phone')
    emit('published', { ...data, category: publishedCategory, title: publishedTitle })
  } catch (error) {
    errors.value = error.data?.errors || []
    failure.value = error.message
    if (error.status === 401) emit('expired')
  } finally {
    publishing.value = false
  }
}

onMounted(() => load('phone'))
onActivated(() => {
  aiFailure.value = ''
  if (catalog.value) failure.value = ''
  else if (!loading.value) load(category.value)
})
</script>

<template>
  <main class="publish-page">
    <div class="publish-header">
      <h1>发布闲置</h1>
      <button v-if="catalog" type="button" class="secondary btn-sm"
        @click="$refs.publishAssistant?.scrollIntoView({ block: 'start' })">查看 AI 发布助手</button>
    </div>

    <div class="content-grid">
      <section class="form-card" aria-label="商品选项表单">
        <div class="card-heading">
          <div>
            <span class="section-index">01</span>
            <h2>选择商品品类</h2>
          </div>
        </div>

        <div class="category-switch" role="group" aria-label="商品品类">
          <button
            type="button"
            :class="{ active: category === 'phone' }"
            @click="load('phone')"
            data-testid="category-phone"
          >
            <DeviceArt category="phone" variant="icon" />
            <span class="cat-btn-text">
              <strong>手机</strong>
              <small>Phone</small>
            </span>
            <span class="check-mark" aria-hidden="true">✓</span>
          </button>

          <button
            type="button"
            :class="{ active: category === 'laptop' }"
            @click="load('laptop')"
            data-testid="category-laptop"
          >
            <DeviceArt category="laptop" variant="icon" />
            <span class="cat-btn-text">
              <strong>笔记本</strong>
              <small>Laptop</small>
            </span>
            <span class="check-mark" aria-hidden="true">✓</span>
          </button>

          <button
            type="button"
            :class="{ active: category === 'pad' }"
            @click="load('pad')"
            data-testid="category-pad"
          >
            <DeviceArt category="pad" variant="icon" />
            <span class="cat-btn-text">
              <strong>平板</strong>
              <small>Pad</small>
            </span>
            <span class="check-mark" aria-hidden="true">✓</span>
          </button>
        </div>

        <p v-if="loading" class="hint" style="margin-top: 16px" role="status">正在加载字典选项…</p>

        <div v-if="failure" class="error-banner" style="margin-top: 16px" role="alert">
          <span class="banner-body">
            <span class="banner-icon" aria-hidden="true">!</span>
            <span>{{ failure }}</span>
          </span>
          <button v-if="!catalog" type="button" class="secondary btn-xs" @click="load(category)">重新加载</button>
        </div>

        <form v-if="catalog" @submit.prevent="validate(false)" novalidate>
          <!-- Section 02: Hardware Configuration -->
          <div class="form-section">
            <div class="card-heading">
              <div>
                <span class="section-index">02</span>
                <h2>确认设备配置</h2>
              </div>
            </div>

            <div class="config-grid">
              <div v-for="field in configFields" :key="field.id" class="select-field">
                <label :for="field.id">{{ field.label }}<span class="asterisk">*</span></label>
                <select
                  :id="field.id"
                  :value="selections[field.id]?.[0] || ''"
                  :aria-invalid="!!fieldErrors(field.id).length"
                  :aria-describedby="fieldErrors(field.id).length ? field.id + '-error' : undefined"
                  @change="choose(field, $event.target.value)"
                >
                  <option value="">请选择{{ field.label }}</option>
                  <option v-for="option in options(field)" :key="option.id" :value="option.id">
                    {{ option.label }}
                  </option>
                </select>
                <p v-if="fieldErrors(field.id).length" :id="field.id + '-error'" class="field-error">
                  {{ fieldErrors(field.id)[0].message }}
                </p>
              </div>
            </div>

            <p class="sku-note" :class="{ matched: !!chosenSku }" data-testid="sku-label">
              <span class="sku-dot" aria-hidden="true"></span>
              <span>{{ chosenSku ? '已匹配：' + chosenSku.label : '选择完整配置后，将匹配唯一 SKU。' }}</span>
            </p>
          </div>

          <!-- Section 03: Device Condition -->
          <div class="form-section">
            <div class="card-heading">
              <div>
                <span class="section-index">03</span>
                <h2>补充实际状态</h2>
              </div>
            </div>

            <fieldset
              v-for="field in stateFields"
              :key="field.id"
              :aria-describedby="fieldErrors(field.id).length ? field.id + '-error' : undefined"
            >
              <legend>
                <span>{{ field.label }}<span class="asterisk">*</span></span>
                <span class="selection-type">{{ field.selection === 'multi' ? '可多选' : '单选' }}</span>
              </legend>
              <div class="option-grid">
                <label
                  v-for="option in options(field)"
                  :key="option.id"
                  class="option-pill"
                  :class="{ chosen: selected(field, option) }"
                >
                  <input
                    :type="field.selection === 'multi' ? 'checkbox' : 'radio'"
                    :name="field.id"
                    :value="option.id"
                    :checked="!!selected(field, option)"
                    @change="choose(field, option.id, $event.target.checked)"
                  />
                  <span>{{ option.label }}</span>
                </label>
              </div>
              <p v-if="fieldErrors(field.id).length" :id="field.id + '-error'" class="field-error">
                {{ fieldErrors(field.id)[0].message }}
              </p>
            </fieldset>

            <!-- Understated Verification & Reset Controls -->
            <div class="form-actions">
              <div class="form-actions-group">
                <button type="submit" class="secondary btn-sm" :disabled="validating" data-testid="local-validate">
                  {{ validating ? '正在校验…' : '校验商品选项' }}
                </button>
                <button
                  type="button"
                  class="reset btn-sm"
                  @click="validate(true)"
                  :disabled="validating"
                  data-testid="server-validate"
                >
                  直接检查后端
                </button>
              </div>
              <button type="button" class="reset btn-sm" @click="load(category)">清空重填</button>
            </div>
          </div>

          <!-- Section 04: AI Assistance + Details + Final Publish -->
          <div class="form-section">
            <div class="card-heading">
              <div>
                <span class="section-index">04</span>
                <h2>填写商品信息与售价</h2>
              </div>
            </div>

            <div ref="publishAssistant" class="ai-panel publish-assistant">
              <div class="ai-panel-head">
                <div><h3>AI 发布助手</h3><p class="hint">填好设备配置与成色后，可以生成文案、估价或检查发布内容。</p></div>
                <div class="style-toolbar">
                  <span class="style-toolbar-label">草稿风格</span>
                  <div class="style-switch" role="group" aria-label="草稿文案风格">
                    <button
                      v-for="item in DRAFT_STYLES"
                      :key="item.id"
                      type="button"
                      class="style-pill"
                      :class="{ active: draftStyle === item.id }"
                      :aria-pressed="draftStyle === item.id"
                      :data-testid="`style-${item.id}`"
                      @click="draftStyle = item.id"
                    >
                      {{ item.label }}
                    </button>
                  </div>
                </div>
                <div class="ai-actions">
                  <button
                    type="button"
                    class="secondary btn-sm"
                    @click="assist('drafts')"
                    :disabled="!!aiBusy"
                    data-testid="ai-draft"
                  >
                    {{ aiBusy === 'drafts' ? '正在生成文案…' : 'AI 生成文案' }}
                  </button>
                  <button
                    type="button"
                    class="secondary btn-sm"
                    @click="assist('quotes')"
                    :disabled="!!aiBusy"
                    data-testid="ai-quote"
                  >
                    {{ aiBusy === 'quotes' ? '正在分析行情…' : 'AI 行情估价' }}
                  </button>
                  <button
                    type="button"
                    class="secondary btn-sm"
                    @click="assist('audit')"
                    :disabled="!!aiBusy"
                    data-testid="ai-audit"
                  >
                    {{ aiBusy === 'audit' ? '正在检查内容…' : '发布前自检' }}
                  </button>
                </div>
              </div>

              <div v-if="aiFailure" class="error-banner" style="margin-top: 12px" role="alert">
                <span class="banner-body">
                  <span class="banner-icon" aria-hidden="true">!</span>
                  <span>{{ aiFailure }}</span>
                </span>
              </div>

              <!-- Draft Card -->
              <section v-if="draft" class="ai-card" data-testid="draft-card" aria-live="polite">
                <div class="ai-card-head">
                  <strong class="ai-source">{{ draft.label }}</strong>
                  <div class="ai-head-tags">
                    <span v-if="draft.style" class="ai-method-tag">风格 · {{ draftStyleLabel(draft.style) }}</span>
                  </div>
                </div>
                <h3>{{ draft.title }}</h3>
                <p class="draft-preview">{{ draft.description }}</p>
                <button type="button" class="secondary btn-sm" @click="applyDraft" data-testid="apply-draft">
                  采用草稿
                </button>
              </section>

              <!-- Pre-Publish Compliance Audit Card -->
              <section
                v-if="auditResult"
                class="ai-card audit-card"
                :class="auditResult.passed ? 'is-pass' : 'is-warn'"
                data-testid="audit-card"
                aria-live="polite"
              >
                <div class="ai-card-head">
                  <strong class="ai-source" :class="auditResult.passed ? 'tone-pass' : 'tone-warn'">
                    {{ auditResult.passed ? '合规自检通过' : '发现待修正项' }}
                  </strong>
                  <span class="ai-method-tag">
                    {{ auditResult.label || (auditResult.generationSource === 'AI_AUDIT' ? 'AI 自检' : '合规自检') }}
                  </span>
                </div>
                <p class="audit-summary">{{ auditResult.summary }}</p>
                <ul v-if="auditResult.items?.length" class="audit-list">
                  <li v-for="(item, idx) in auditResult.items" :key="idx" class="audit-item">
                    <span class="audit-badge" :class="`level-${(item.level || 'INFO').toLowerCase()}`">
                      {{ auditLevelLabel(item.level) }}
                    </span>
                    <span class="audit-msg">{{ item.message }}</span>
                  </li>
                </ul>
                <details
                  v-if="auditResult.trace?.length || auditResult.requestId"
                  class="agent-trace"
                  data-testid="audit-trace"
                >
                  <summary>分析步骤（{{ auditResult.trace?.length || 0 }} 步）</summary>
                  <p v-if="auditResult.requestId" class="trace-request-id">Request ID：{{ auditResult.requestId }}</p>
                  <ul v-if="auditResult.trace?.length" class="trace-list">
                    <li v-for="(step, idx) in auditResult.trace" :key="idx" class="trace-row">
                      <div class="trace-row-head">
                        <span class="trace-tool">{{ toolDisplayName(step.tool) }} <code>{{ step.tool }}</code></span>
                        <span class="trace-meta">
                          <span class="trace-status" :class="`status-${(step.status || 'OK').toLowerCase()}`">{{ step.status }}</span>
                          <span class="trace-ms tabular">{{ step.elapsedMs }} ms</span>
                        </span>
                      </div>
                      <p class="trace-summary">{{ step.summary }}</p>
                    </li>
                  </ul>
                </details>
              </section>

              <!-- Market Reference Price Card with Visual Scale Bar -->
              <section v-if="quoteCard" class="ai-card quote-card" data-testid="quote-card" aria-live="polite">
                <div class="ai-card-head">
                  <strong class="ai-source">近期行情参考</strong>
                  <span class="ai-method-tag">
                    {{ quoteCard.generationSource === 'AI_TOOL' ? 'AI 分析' : '行情统计' }}
                  </span>
                </div>

                <template v-if="quoteCard.quote.medianFen != null">
                  <div class="quote-headline">
                    <p class="reference-price">
                      建议 ¥{{ referenceYuan(quoteCard.quote.medianFen).toLocaleString('zh-CN') }}
                    </p>
                    <p class="quote-range-text">
                      参考区间 ¥{{ referenceYuan(quoteCard.quote.q25Fen).toLocaleString('zh-CN') }} ～ ¥{{
                        referenceYuan(quoteCard.quote.q75Fen).toLocaleString('zh-CN')
                      }}
                    </p>
                  </div>

                  <!-- Pure CSS Interquartile Price Scale Bar -->
                  <div v-if="priceScale" class="price-scale">
                    <div class="scale-track-wrap" aria-hidden="true">
                      <div class="scale-track">
                        <div
                          class="scale-band"
                          :style="{ left: `${priceScale.bandLeft}%`, width: `${priceScale.bandWidth}%` }"
                        ></div>
                        <span class="scale-median-tick" :style="{ left: `${priceScale.medianPct}%` }"></span>
                        <span
                          v-if="priceScale.seller"
                          class="scale-seller-marker"
                          :class="`pos-${priceScale.seller.position}`"
                          :style="{ left: `${priceScale.seller.pct}%` }"
                        ></span>
                      </div>
                    </div>

                    <div class="scale-ticks">
                      <span>Q25 ¥{{ priceScale.q25Yuan.toLocaleString('zh-CN') }}</span>
                      <strong>建议中位价 ¥{{ priceScale.medianYuan.toLocaleString('zh-CN') }}</strong>
                      <span>Q75 ¥{{ priceScale.q75Yuan.toLocaleString('zh-CN') }}</span>
                    </div>

                    <div v-if="priceScale.seller" class="seller-compare-row">
                      <span class="seller-compare-label">
                        <span class="seller-dot" :class="`pos-${priceScale.seller.position}`" aria-hidden="true"></span>
                        <span>当前定价 ¥{{ priceScale.seller.formatted }}</span>
                      </span>
                      <span class="seller-position-pill" :class="`pos-${priceScale.seller.position}`">
                        {{ priceScale.seller.label }}
                        <template v-if="priceScale.seller.diffPct !== 0">
                          （{{ priceScale.seller.diffPct > 0 ? '+' : '' }}{{ priceScale.seller.diffPct }}%）
                        </template>
                      </span>
                    </div>
                  </div>

                  <!-- Three-Tier Pricing Strategy Capsules -->
                  <div v-if="priceInsights.strategies.length" class="strategy-pills" data-testid="strategy-pills">
                    <button
                      v-for="tier in priceInsights.strategies"
                      :key="tier.key"
                      type="button"
                      class="strategy-pill tabular"
                      :class="{ 'is-recommended': tier.recommended }"
                      :data-testid="`strategy-${tier.key}`"
                      @click="applyStrategy(tier.fen)"
                    >
                      <span class="strategy-label">{{ tier.label }}</span>
                      <strong>¥{{ tier.yuan.toLocaleString('zh-CN') }}</strong>
                    </button>
                  </div>

                  <div class="quote-actions-row">
                    <button type="button" class="secondary btn-sm" @click="applyQuote" data-testid="apply-quote">
                      采用建议价（仍可修改）
                    </button>
                  </div>
                </template>

                <p v-else class="reference-price insufficient" data-testid="insufficient-samples">
                  暂无足够成交数据
                </p>

                <!-- Price Factors & Active Market Comp Quick Strip -->
                <div
                  v-if="priceInsights.discount || priceInsights.comp"
                  class="quote-insights-bar"
                  data-testid="quote-insights"
                >
                  <div v-if="priceInsights.discount" class="insight-item">
                    <span class="insight-label">{{ priceInsights.discount.label }}</span>
                    <strong class="insight-value tabular" :class="`tone-${priceInsights.discount.tone}`">
                      {{ priceInsights.discount.value }}
                    </strong>
                  </div>
                  <div v-if="priceInsights.comp" class="insight-item">
                    <span class="insight-label">{{ priceInsights.comp.label }}</span>
                    <strong class="insight-value tabular" :class="`tone-${priceInsights.comp.tone}`">
                      {{ priceInsights.comp.value }}
                    </strong>
                  </div>
                </div>

                <div class="quote-meta-footer">
                  <p class="quote-explanation">{{ quoteCard.explanation }}</p>
                  <p class="sample-count">{{ quoteCard.quote.source === 'SIMULATED' ? '模拟行情' : '成交样本' }} · {{ quoteCard.quote.count }} 条 · {{ quoteCard.quote.asOf }}</p>
                </div>

                <!-- Collapsible Analysis Trace -->
                <details
                  v-if="priceInsights.trace.length || quoteCard.requestId || quoteCard.quote.asOf"
                  class="agent-trace"
                  data-testid="quote-trace"
                >
                  <summary>分析步骤（{{ priceInsights.trace.length }} 步）</summary>
                  <p v-if="quoteCard.quote.asOf" class="trace-request-id">
                    数据快照：{{ quoteCard.quote.asOf }}<template v-if="quoteCard.quote.sampleVersion"> · {{ quoteCard.quote.sampleVersion }}</template>
                  </p>
                  <p v-if="quoteCard.requestId" class="trace-request-id">Request ID：{{ quoteCard.requestId }}</p>
                  <ul v-if="priceInsights.trace.length" class="trace-list">
                    <li v-for="(step, idx) in priceInsights.trace" :key="idx" class="trace-row">
                      <div class="trace-row-head">
                        <span class="trace-tool">{{ toolDisplayName(step.tool) }} <code>{{ step.tool }}</code></span>
                        <span class="trace-meta">
                          <span class="trace-status" :class="`status-${(step.status || 'OK').toLowerCase()}`">{{ step.status }}</span>
                          <span class="trace-ms tabular">{{ step.elapsedMs }} ms</span>
                        </span>
                      </div>
                      <p class="trace-summary">{{ step.summary }}</p>
                    </li>
                  </ul>
                </details>
              </section>
            </div>

            <div class="publish-fields">
              <div class="field-group">
                <label for="listing-photos">商品实拍 <span class="hint">（最多四张）</span></label>
                <input id="listing-photos" type="file" multiple accept="image/jpeg,image/png,image/webp"
                  :disabled="photoBusy || publishing || photos.length >= 4" @change="preparePhotos" />
                <p class="hint">建议上传正反面、开机画面和瑕疵近照。照片将在商品详情公开显示。</p>
                <p v-if="photoBusy" class="hint" role="status">正在处理照片…</p>
                <p v-if="photoError" class="error-banner" role="alert">{{ photoError }}</p>
                <div v-if="photos.length" class="photo-previews">
                  <div v-for="(photo, index) in photos" :key="index">
                    <img :src="photo" :alt="'商品实拍 ' + (index + 1)" />
                    <button class="reset btn-sm" type="button" :disabled="publishing || photoBusy" @click="removePhoto(index)">移除</button>
                  </div>
                </div>
              </div>
              <div class="field-group">
                <label for="listing-title">商品标题<span class="asterisk">*</span></label>
                <input
                  id="listing-title"
                  v-model="title"
                  maxlength="160"
                  placeholder="例如：自用 iPhone 17 8GB/256GB，配件齐全"
                  required
                />
              </div>

              <div class="field-group">
                <label for="listing-description">商品详情<span class="asterisk">*</span></label>
                <textarea
                  id="listing-description"
                  v-model="description"
                  maxlength="10000"
                  rows="5"
                  placeholder="补充使用时长、屏幕/外观细节、交付方式及买家需知事项"
                  required
                />
              </div>

              <div class="field-group">
                <label for="listing-price">确认售价（元）<span class="asterisk">*</span></label>
                <div class="price-input-wrap">
                  <span class="price-input-prefix" aria-hidden="true">¥</span>
                  <input
                    id="listing-price"
                    v-model="price"
                    inputmode="decimal"
                    placeholder="例如：4600.00"
                    required
                  />
                </div>
              </div>

              <label class="confirmation">
                <input type="checkbox" v-model="confirmed" data-testid="confirm-price" />
                <span>我已核对商品描述，并确认以上售价</span>
              </label>

              <div class="publish-submit-row">
                <button
                  type="button"
                  class="primary"
                  @click="publish"
                  :disabled="publishing || validating || photoBusy"
                  data-testid="publish-submit"
                >
                  {{ publishing ? '正在发布…' : props.session ? '确认发布商品' : '登录后发布' }}
                </button>
              </div>
            </div>
          </div>
        </form>
      </section>

      <!-- Live Product Dossier Sidebar -->
      <aside class="dossier-column">
        <section class="summary-card">
          <div class="summary-head">
            <h2>实时商品档案</h2>
            <span class="drawer-category-tag">{{ categoryLabel(category) }}</span>
          </div>

          <DeviceArt
            :category="category"
            variant="preview"
            :condition-label="liveConditionLabel"
            :spec-badge="liveModelLabel"
          />

          <p class="summary-sku" :class="{ empty: !chosenSku }">
            {{ chosenSku?.label || '待完成基础配置匹配' }}
          </p>

          <div v-if="liveSummaryChips.length" class="dossier-chips">
            <span
              v-for="(chip, idx) in liveSummaryChips"
              :key="idx"
              class="spec-chip"
              :class="`tone-${chip.tone}`"
            >
              {{ chip.text }}
            </span>
          </div>
          <p v-else class="dossier-placeholder">选择左侧配置与成色选项后，此处将实时汇总参数与瑕疵标签。</p>

          <div class="progress-line">
            <span>信息完整度</span>
            <strong class="progress-count">{{ filled }} / {{ catalog?.fields.length || '—' }}</strong>
          </div>
          <progress :value="filled" :max="catalog?.fields.length || 1" />

          <p v-if="catalog?.version" class="summary-version-note">配置库 {{ catalog.version }}</p>
        </section>
      </aside>
    </div>

    <!-- Validation Result Card -->
    <section
      v-if="outcome"
      class="result-card"
      :class="{ success: outcome.valid }"
      role="status"
      data-testid="validation-result"
    >
      <div class="result-head">
        <h2>{{ outcome.valid ? '选项完整，校验通过' : '还有一些信息需要确认' }}</h2>
        <span class="result-source">{{ outcome.source }}{{ outcome.status ? ' · HTTP ' + outcome.status : '' }}</span>
      </div>
      <p v-if="outcome.valid">已确认品类、SKU 和全部选项相互兼容。填写商品信息并确认售价后即可发布。</p>
      <ul v-else>
        <li v-for="(error, i) in errors" :key="i">
          <strong>{{ catalog?.fields.find(f => f.id === error.field)?.label || error.field }}</strong>：{{
            error.message
          }}
          <small v-if="error.allowedValues?.length">
            可补选：{{ error.allowedValues.map(v => v.label).join('、') }}
          </small>
        </li>
      </ul>
      <details v-if="outcome.data">
        <summary>查看校验响应</summary>
        <pre>{{ JSON.stringify(outcome.data, null, 2) }}</pre>
      </details>
    </section>
  </main>
</template>
