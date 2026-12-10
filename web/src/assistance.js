import { api } from './api.js'

export const referenceYuan = fen => fen == null ? null : Math.round(fen / 100)

export const DRAFT_STYLES = [
  { id: 'objective', label: '客观参数' },
  { id: 'sincere', label: '自用真诚' },
  { id: 'concise', label: '极简速出' }
]

export function draftStyleLabel(style) {
  return DRAFT_STYLES.find(item => item.id === style)?.label || '客观参数'
}

const AI_PATHS = {
  drafts: '/api/ai/drafts',
  quotes: '/api/ai/quotes',
  audit: '/api/ai/drafts/audit'
}

const FALLBACK_PATHS = {
  drafts: '/api/trade/drafts/template',
  quotes: '/api/trade/quotes',
  audit: '/api/trade/drafts/audit'
}

export const ADVISOR_UNAVAILABLE_MESSAGE = 'AI 选机顾问暂时繁忙，您可直接浏览列表或筛选查看。'

export const ADVISOR_PRESETS = [
  '预算 5000 内，帮我挑一台性价比最高的在售手机',
  '推荐无明显瑕疵、适合办公开发的在售笔记本',
  '对比当前在售平板并列出验机重点',
  '帮我找低于行情中位价的捡漏在售数码'
]

export async function requestAssistance(kind, payload, token, request = api) {
  if (!AI_PATHS[kind]) throw new Error('不支持的辅助操作')
  const options = {method: 'POST', token, body: payload, timeoutMs: 38000}
  try { return await request(AI_PATHS[kind], options) }
  catch (error) {
    if (error.status && error.status < 500) throw error
    return request(FALLBACK_PATHS[kind], {...options, timeoutMs: 5000})
  }
}

export async function requestAdvisor(payload, token, request = api) {
  try {
    return await request('/api/ai/advisor', {
      method: 'POST',
      token,
      body: payload,
      timeoutMs: 38000
    })
  } catch (error) {
    if (error.status && error.status < 500) throw error
    const offline = new Error(ADVISOR_UNAVAILABLE_MESSAGE)
    offline.status = error.status
    offline.data = error.data
    offline.network = error.network
    offline.timeout = error.timeout
    offline.aiUnavailable = true
    throw offline
  }
}
