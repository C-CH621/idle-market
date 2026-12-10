<script setup>
import { ref, watch, nextTick } from 'vue'
import { requestAdvisor, referenceYuan, ADVISOR_PRESETS } from './assistance.js'
import { splitMoney, categoryLabel, toolDisplayName } from './display.js'
import { yuanToFen } from './market.js'

const props = defineProps({
  open: { type: Boolean, default: false },
  session: { type: Object, default: null },
  initialCategory: { type: String, default: '' }
})

const emit = defineEmits(['close', 'login', 'expired', 'select-listing'])

const query = ref('')
const preferredCategory = ref('')
const maxBudgetYuan = ref('')
const messages = ref([])
const sending = ref(false)
const formError = ref('')
const offlineMessage = ref('')
const scrollContainer = ref(null)

let sessionRevision = 0

watch(() => props.open, (isOpen) => {
  if (isOpen) {
    formError.value = ''
    if (!preferredCategory.value && props.initialCategory) {
      preferredCategory.value = props.initialCategory
    }
    scrollToBottom()
  }
})

watch(() => props.session?.user?.id, () => {
  sessionRevision++
  messages.value = []
  sending.value = false
  formError.value = ''
  offlineMessage.value = ''
})

function scrollToBottom() {
  nextTick(() => {
    const el = scrollContainer.value
    if (el) el.scrollTop = el.scrollHeight
  })
}

function clearConversation() {
  sessionRevision++
  messages.value = []
  formError.value = ''
  offlineMessage.value = ''
  sending.value = false
}

function verdictTone(verdict) {
  if (verdict === '超值捡漏') return 'tone-good'
  if (verdict === '价格合理') return 'tone-pine'
  if (verdict === '略高于行情') return 'tone-warn'
  return 'tone-neutral'
}

function buildHistory() {
  return messages.value
    .filter(m => m.role === 'user' || m.role === 'assistant')
    .slice(-6)
    .map(m => ({
      role: m.role,
      content: String(m.role === 'user' ? m.text : m.reply || '').trim().slice(0, 600)
    }))
    .filter(t => t.content.length > 0)
}

async function ask(presetText = null) {
  if (sending.value) return
  if (!props.session) {
    emit('login')
    return
  }

  const text = (presetText ?? query.value).trim()
  if (text.length < 2 || text.length > 400) {
    formError.value = '请输入 2–400 字的选购需求。'
    return
  }

  let maxBudgetFen = null
  const rawBudget = String(maxBudgetYuan.value ?? '').trim()
  if (rawBudget) {
    try {
      maxBudgetFen = yuanToFen(rawBudget)
    } catch (err) {
      formError.value = err.message || '最高预算格式不正确，请输入正数金额（元）。'
      return
    }
  }

  formError.value = ''
  offlineMessage.value = ''

  const history = buildHistory()
  messages.value.push({ id: `u-${Date.now()}-${Math.random()}`, role: 'user', text })
  if (presetText === null) query.value = ''
  scrollToBottom()

  const rev = sessionRevision
  sending.value = true
  try {
    const payload = {
      query: text,
      history,
      preferredCategory: preferredCategory.value || null,
      maxBudgetFen
    }
    const response = await requestAdvisor(payload, props.session.accessToken)
    if (rev !== sessionRevision) return
    messages.value.push({
      id: `a-${Date.now()}-${Math.random()}`,
      role: 'assistant',
      ...response
    })
    scrollToBottom()
  } catch (error) {
    if (rev !== sessionRevision) return
    if (error.status === 401) {
      emit('expired')
      return
    }
    if (error.aiUnavailable || error.status >= 500 || error.network || error.timeout) {
      offlineMessage.value = error.message || 'AI 选机顾问暂时繁忙，您可直接浏览列表或筛选查看。'
    } else {
      formError.value = error.message || '请求失败，请调整需求后重试。'
    }
    scrollToBottom()
  } finally {
    if (rev === sessionRevision) sending.value = false
  }
}

function handleComposerKeydown(event) {
  if (event.key === 'Enter' && !event.shiftKey && !event.isComposing) {
    event.preventDefault()
    ask()
  }
}
</script>

<template>
  <div v-if="open" class="drawer-backdrop" @click.self="emit('close')">
    <section
      class="detail-drawer advisor-drawer"
      role="dialog"
      aria-modal="true"
      aria-label="AI 选机顾问"
      data-testid="advisor-drawer"
    >
      <div class="drawer-header advisor-header">
        <div class="drawer-header-left">
          <span class="advisor-title-badge" aria-hidden="true">AI</span>
          <div class="advisor-header-copy">
            <h2>AI 选机顾问</h2>
            <span class="advisor-readonly-tag">智能选机 · 行情比价 · 验机建议</span>
          </div>
        </div>
        <div class="advisor-header-actions">
          <button
            v-if="session && messages.length"
            type="button"
            class="reset btn-xs"
            @click="clearConversation"
            data-testid="advisor-clear"
          >
            清空对话
          </button>
          <button type="button" class="reset btn-sm" @click="emit('close')" data-testid="advisor-close">
            收起 ×
          </button>
        </div>
      </div>

      <!-- Unauthenticated Gate inside Drawer (Never blocks traditional browsing) -->
      <div v-if="!session" class="drawer-body advisor-gate">
        <div class="advisor-gate-card">
          <span class="advisor-gate-kicker">AI 选机顾问</span>
          <h3>登录后开启智能选机与比价</h3>
          <p>
            告诉我你的预算、用途或心仪机型，帮你从在售数码中挑出高性价比好物，并整理验机要点。
          </p>
          <ul class="advisor-gate-points">
            <li>按预算与用途筛选在售好物，快速锁定合适机型</li>
            <li>对照近期行情判断性价比，一眼看清值不值得买</li>
            <li>结合成色与瑕疵生成专属线下验机清单</li>
          </ul>
          <div class="advisor-gate-actions">
            <button type="button" class="primary" @click="emit('login')" data-testid="advisor-login">
              去登录
            </button>
            <button type="button" class="secondary" @click="emit('close')">
              继续逛逛好物
            </button>
          </div>
        </div>
      </div>

      <!-- Authenticated Interactive Advisor -->
      <template v-else>
        <div class="advisor-toolbar">
          <div class="advisor-filter-row">
            <select v-model="preferredCategory" aria-label="偏好品类" data-testid="advisor-category">
              <option value="">全部品类</option>
              <option value="phone">手机</option>
              <option value="laptop">笔记本</option>
              <option value="pad">平板</option>
            </select>
            <div class="advisor-budget-wrap">
              <span class="advisor-budget-prefix" aria-hidden="true">≤ ¥</span>
              <input
                v-model="maxBudgetYuan"
                type="text"
                inputmode="decimal"
                maxlength="10"
                aria-label="最高预算（元）"
                placeholder="最高预算（选填）"
                data-testid="advisor-budget"
              />
            </div>
          </div>

          <div class="advisor-presets" role="group" aria-label="快捷提问">
            <button
              v-for="(preset, idx) in ADVISOR_PRESETS"
              :key="idx"
              type="button"
              class="advisor-preset-pill"
              :disabled="sending"
              :data-testid="`advisor-preset-${idx}`"
              @click="ask(preset)"
            >
              {{ preset }}
            </button>
          </div>
        </div>

        <div ref="scrollContainer" class="drawer-body advisor-messages">
          <div v-if="!messages.length && !offlineMessage" class="advisor-welcome">
            <p class="advisor-welcome-title">AI 选机顾问</p>
            <p class="advisor-welcome-sub">
              告诉我你的预算、用途或心仪机型，帮你从在售数码中挑出高性价比好物，并整理验机要点。
            </p>
          </div>

          <template v-for="msg in messages" :key="msg.id">
            <!-- User Turn -->
            <div v-if="msg.role === 'user'" class="advisor-turn is-user">
              <div class="advisor-user-bubble">{{ msg.text }}</div>
            </div>

            <!-- Assistant Turn -->
            <article v-else class="advisor-turn is-assistant" data-testid="advisor-reply">
              <div class="advisor-reply-card">
                <div class="advisor-reply-head">
                  <span
                    class="advisor-source-badge"
                    :class="msg.generationSource === 'AI_AGENT' ? 'is-ai' : 'is-rule'"
                    data-testid="advisor-source"
                  >
                    {{ msg.label || (msg.generationSource === 'AI_AGENT' ? 'AI 选机顾问' : '智能比价') }}
                  </span>
                </div>

                <p class="advisor-reply-text">{{ msg.reply }}</p>

                <!-- Grounded Active Listing Recommendation Cards -->
                <div v-if="msg.recommendations?.length" class="advisor-rec-list">
                  <section
                    v-for="rec in msg.recommendations"
                    :key="rec.listingId"
                    class="advisor-rec-card"
                    :data-listing-id="rec.listingId"
                    data-testid="advisor-rec-card"
                  >
                    <div class="advisor-rec-top">
                      <span class="drawer-category-tag">{{ categoryLabel(rec.category) }}</span>
                      <span class="advisor-value-badge" :class="verdictTone(rec.valueVerdict)">
                        {{ rec.valueBadge || rec.valueVerdict }}
                      </span>
                    </div>

                    <h3 class="advisor-rec-title">{{ rec.title }}</h3>

                    <div class="advisor-price-grid tabular">
                      <div class="advisor-price-cell">
                        <span class="advisor-price-label">当前挂牌价</span>
                        <strong class="advisor-price-val">
                          ¥{{ splitMoney(rec.priceFen).whole }}<small>{{ splitMoney(rec.priceFen).decimal }}</small>
                        </strong>
                      </div>
                      <div class="advisor-price-cell">
                        <span class="advisor-price-label">
                          模拟行情中位价{{ rec.sampleCount ? `（${rec.sampleCount} 条）` : '' }}
                        </span>
                        <strong v-if="rec.medianFen != null" class="advisor-price-median">
                          ¥{{ referenceYuan(rec.medianFen).toLocaleString('zh-CN') }}
                          <span v-if="rec.q25Fen != null && rec.q75Fen != null" class="advisor-price-iqr">
                            区间 ¥{{ referenceYuan(rec.q25Fen).toLocaleString('zh-CN') }}–¥{{ referenceYuan(rec.q75Fen).toLocaleString('zh-CN') }}
                          </span>
                        </strong>
                        <span v-else class="advisor-price-na">暂无模拟行情参考</span>
                      </div>
                    </div>

                    <p class="advisor-rec-reason">{{ rec.reason }}</p>

                    <div v-if="rec.riskAlerts?.length" class="advisor-risks" data-testid="advisor-risk-alerts">
                      <span v-for="(alert, aIdx) in rec.riskAlerts" :key="aIdx" class="advisor-risk-chip">
                        ! {{ alert }}
                      </span>
                    </div>

                    <details v-if="rec.inspectionChecklist?.length" class="advisor-checklist">
                      <summary>线下验机清单（{{ rec.inspectionChecklist.length }} 项）</summary>
                      <ul class="advisor-checklist-items">
                        <li v-for="(step, sIdx) in rec.inspectionChecklist" :key="sIdx">
                          <label class="checklist-label">
                            <input type="checkbox" />
                            <span>{{ step }}</span>
                          </label>
                        </li>
                      </ul>
                    </details>

                    <div class="advisor-rec-footer">
                      <span class="advisor-rec-id">ID: {{ rec.listingId.slice(0, 8) }}…</span>
                      <button
                        type="button"
                        class="primary btn-sm"
                        data-testid="advisor-open-listing"
                        @click="emit('select-listing', rec.listingId)"
                      >
                        查看详情并下单
                      </button>
                    </div>
                  </section>
                </div>

                <!-- Follow-up Suggestions -->
                <div v-if="msg.followUpQuestions?.length" class="advisor-followups">
                  <span class="advisor-followup-label">继续追问</span>
                  <div class="advisor-followup-chips">
                    <button
                      v-for="(fq, fIdx) in msg.followUpQuestions"
                      :key="fIdx"
                      type="button"
                      class="advisor-followup-btn"
                      :disabled="sending"
                      @click="ask(fq)"
                    >
                      {{ fq }}
                    </button>
                  </div>
                </div>

                <!-- Collapsible Analysis Steps -->
                <details
                  v-if="msg.trace?.length || msg.requestId"
                  class="agent-trace"
                  data-testid="advisor-trace"
                >
                  <summary>分析步骤（{{ msg.trace?.length || 0 }} 步）</summary>
                  <p v-if="msg.requestId" class="trace-request-id">Request ID：{{ msg.requestId }}</p>
                  <ul v-if="msg.trace?.length" class="trace-list">
                    <li v-for="(step, tIdx) in msg.trace" :key="tIdx" class="trace-row">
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
              </div>
            </article>
          </template>

          <!-- Thinking State -->
          <div v-if="sending" class="advisor-thinking" role="status" aria-live="polite">
            <span class="advisor-thinking-dot" aria-hidden="true"></span>
            <span>正在检索在售商品并比对近期行情…</span>
          </div>

          <!-- Graceful AI Service Offline Notice (HTTP 503 / 502 / Network) -->
          <div v-if="offlineMessage" class="advisor-offline-card" role="alert" data-testid="advisor-offline">
            <div class="advisor-offline-head">
              <strong>AI 选机顾问暂时繁忙</strong>
            </div>
            <p>{{ offlineMessage }}</p>
            <button type="button" class="secondary btn-sm" @click="emit('close')">
              返回逛逛好物
            </button>
          </div>
        </div>

        <form class="advisor-composer" @submit.prevent="ask()">
          <p v-if="formError" class="field-error advisor-form-error" role="alert">{{ formError }}</p>
          <div class="advisor-composer-row">
            <textarea
              v-model="query"
              rows="2"
              maxlength="400"
              :disabled="sending"
              placeholder="描述预算、用途、机型或瑕疵容忍度（如：预算 5000 内挑一台无瑕疵手机）"
              aria-label="输入选机需求"
              data-testid="advisor-input"
              @keydown="handleComposerKeydown"
            ></textarea>
            <button
              type="submit"
              class="primary advisor-send-btn"
              :disabled="sending || !query.trim()"
              data-testid="advisor-submit"
            >
              {{ sending ? '比价中…' : '发送' }}
            </button>
          </div>
        </form>
      </template>
    </section>
  </div>
</template>
