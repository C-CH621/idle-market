<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { api } from './api.js'
import { formatTime, money } from './market.js'
import { prepareJpeg } from './images.js'

const props = defineProps({ session: Object, initialConversation: Object })
const emit = defineEmits(['login', 'expired', 'listing', 'read'])
const inbox = ref([])
const active = ref(null)
const history = ref([])
const hasEarlier = ref(false)
const hasMoreConversations = ref(false)
const loading = ref(false)
const sending = ref(false)
const readingPhoto = ref(false)
const text = ref('')
const photo = ref('')
const photos = ref({})
const error = ref('')
const inboxError = ref('')
const messagesEl = ref(null)
const token = computed(() => props.session?.accessToken)
let timer
let revision = 0
let lastRead = 0
let clientId = null
let refreshing = false
let alive = true
const loadingPhotos = new Set()
const drafts = new Map()

const root = '/api/trade/chat/conversations'
const address = id => root + '/' + id

watch([text, photo], () => { clientId = null }, { flush: 'sync' })

function fail(caught) {
  error.value = caught.message
  if (caught.status === 401) emit('expired')
}

function removePhotoUrls() {
  for (const url of Object.values(photos.value)) URL.revokeObjectURL(url)
  photos.value = {}
  loadingPhotos.clear()
}

function unread(item) {
  return item.latestMessage > (item.buyerId === props.session?.user.id ? item.buyerRead : item.sellerRead)
}

async function openConversation(item) {
  if (item.id === active.value?.id) return
  rememberDraft()
  revision++
  lastRead = 0
  removePhotoUrls()
  active.value = item
  history.value = []
  hasEarlier.value = false
  const draft = drafts.get(item.id)
  text.value = draft?.text ?? ''
  photo.value = draft?.photo ?? ''
  clientId = draft?.clientId ?? null
  error.value = ''
  loading.value = true
  try { await refreshConversation(true) }
  catch (caught) { fail(caught) }
  finally { loading.value = false }
}

function rememberDraft() {
  if (!active.value) return
  if (text.value || photo.value) drafts.set(active.value.id, { text: text.value, photo: photo.value, clientId })
  else drafts.delete(active.value.id)
}

function backToInbox() {
  rememberDraft()
  revision++
  removePhotoUrls()
  active.value = null
}

function scrollToLatest() {
  nextTick(() => {
    if (messagesEl.value) messagesEl.value.scrollTop = messagesEl.value.scrollHeight
  })
}

async function loadPhoto(conversationId, messageId, currentRevision) {
  if (photos.value[messageId] || loadingPhotos.has(messageId)) return
  loadingPhotos.add(messageId)
  try {
    const result = await fetch(address(conversationId) + '/photos/' + messageId, {
      headers: { Authorization: 'Bearer ' + token.value }
    })
    if (!result.ok || currentRevision !== revision) return
    const data = await result.blob()
    if (currentRevision === revision) photos.value[messageId] = URL.createObjectURL(data)
  } catch {
    // The next refresh can retrieve an image after a temporary connection failure.
  } finally {
    if (currentRevision === revision) loadingPhotos.delete(messageId)
  }
}

function loadPhotos(items, id, currentRevision) {
  for (const message of items.filter(item => item.hasPhoto)) void loadPhoto(id, message.id, currentRevision)
}

async function refreshConversation(initial = false) {
  if (!active.value || !token.value) return
  const id = active.value.id
  const currentRevision = revision
  const items = await api(address(id) + '/messages', { token: token.value })
  if (currentRevision !== revision) return
  const previousLast = history.value.at(-1)?.id ?? 0
  const keepEarlier = history.value.filter(item => item.id < (items[0]?.id ?? 0))
  history.value = [...keepEarlier, ...items]
  if (initial) hasEarlier.value = items.length === 40
  loadPhotos(items, id, currentRevision)
  const latest = items.at(-1)?.id ?? 0
  if (latest > previousLast) scrollToLatest()
  if (latest > lastRead && !document.hidden) {
    await api(address(id) + '/read', { method: 'POST', token: token.value, body: { lastSeen: latest } })
    if (currentRevision === revision) {
      lastRead = latest
      emit('read')
    }
  }
}

async function loadEarlier() {
  const first = history.value[0]?.id
  if (!first || loading.value) return
  const id = active.value.id
  const currentRevision = revision
  loading.value = true
  try {
    const items = await api(address(id) + '/messages?before=' + first, { token: token.value })
    if (currentRevision !== revision) return
    const currentHeight = messagesEl.value?.scrollHeight ?? 0
    const currentPosition = messagesEl.value?.scrollTop ?? 0
    history.value = [...items, ...history.value.filter(item => item.id >= first)]
    hasEarlier.value = items.length === 40
    loadPhotos(items, id, currentRevision)
    await nextTick()
    if (messagesEl.value) messagesEl.value.scrollTop = currentPosition + messagesEl.value.scrollHeight - currentHeight
  } catch (caught) { fail(caught) }
  finally { loading.value = false }
}

async function refresh(more = false) {
  if (!alive || !token.value || refreshing || document.hidden) return
  refreshing = true
  try {
    const offset = more ? inbox.value.length : 0
    const items = await api(root + '?offset=' + offset, { token: token.value })
    if (!alive) return
    if (offset === 0) {
      const ids = new Set(items.map(item => item.id))
      inbox.value = [...items, ...inbox.value.slice(50).filter(item => !ids.has(item.id))]
    } else inbox.value = [...inbox.value, ...items.filter(item => !inbox.value.some(old => old.id === item.id))]
    if (more || inbox.value.length <= 50) hasMoreConversations.value = items.length === 50
    const current = inbox.value.find(item => item.id === active.value?.id)
    if (current) active.value = current
    inboxError.value = ''
    if (!loading.value && !sending.value) await refreshConversation()
  } catch (caught) {
    inboxError.value = caught.message
    if (caught.status === 401) emit('expired')
  } finally { refreshing = false }
}

async function selectPhoto(event) {
  const file = event.target.files[0]
  event.target.value = ''
  if (!file) return
  readingPhoto.value = true
  error.value = ''
  try { photo.value = await prepareJpeg(file) }
  catch (caught) { fail(caught) }
  finally { readingPhoto.value = false }
}

async function send() {
  if (!active.value || sending.value || readingPhoto.value || !(text.value.trim() || photo.value)) return
  const id = active.value.id
  sending.value = true
  error.value = ''
  clientId ??= crypto.randomUUID()
  try {
    const item = await api(address(id) + '/messages', {
      method: 'POST', token: token.value, timeoutMs: 19500,
      body: { clientId, text: text.value.trim(), photo: photo.value ? photo.value.split(',')[1] : null }
    })
    if (active.value?.id !== id) return
    if (!history.value.some(message => message.id === item.id)) history.value = [...history.value, item]
    text.value = ''
    photo.value = ''
    drafts.delete(id)
    emit('read')
    loadPhotos([item], id, revision)
    scrollToLatest()
  } catch (caught) {
    fail(caught)
  } finally { sending.value = false }
}

onMounted(async () => {
  if (props.initialConversation && token.value) await openConversation(props.initialConversation)
  await refresh()
  if (alive) timer = setInterval(refresh, 4000)
})
onBeforeUnmount(() => { alive = false; clearInterval(timer); revision++; removePhotoUrls() })
</script>

<template>
  <main class="chat-page">
    <div class="chat-title">
      <h1>消息</h1>
      <p v-if="session" class="hint">下单前，可以在这里问配置、看细节、沟通面交。</p>
    </div>
    <section v-if="!session" class="empty-state">
      <p>登录后查看和发送商品私信。</p>
      <button type="button" class="primary btn-sm" @click="emit('login')">登录 / 注册</button>
    </section>
    <div v-else class="chat-grid" :class="{ 'chat-is-open': active }">
      <aside class="chat-inbox" aria-label="对话列表">
        <div class="handoff-heading">
          <h2>我的对话</h2>
          <button class="reset btn-sm" type="button" @click="refresh()">刷新</button>
        </div>
        <p v-if="inboxError" class="error-banner" role="alert">{{ inboxError }}</p>
        <p v-if="!inbox.length" class="hint">打开在售商品，点击「聊一聊」开始对话。卖家可以在这里收到买家的消息。</p>
        <button v-for="item in inbox" :key="item.id" type="button" class="chat-thread"
          :aria-current="active?.id === item.id ? 'true' : undefined" :disabled="sending || readingPhoto" @click="openConversation(item)">
          <strong>{{ item.title }}</strong>
          <small>{{ item.sellerId === session.user.id ? '买家 · ' + item.buyerId.slice(0, 6) : '卖家' }} · {{ formatTime(item.updatedAt) }}</small>
          <span v-if="unread(item)" class="chat-unread">未读</span>
        </button>
        <button v-if="hasMoreConversations" class="secondary btn-sm" type="button" @click="refresh(true)">更多对话</button>
      </aside>
      <section v-if="active" class="chat-room" aria-label="商品私信">
        <div class="chat-room-header">
          <button type="button" class="reset btn-sm chat-back" :disabled="sending || readingPhoto"
            @click="backToInbox">返回消息</button>
          <div><h2>{{ active.title }}</h2><small>挂牌 ¥{{ money(active.priceFen) }}</small></div>
          <button type="button" class="secondary btn-sm" @click="emit('listing', active.listingId)">查看商品</button>
        </div>
        <div ref="messagesEl" class="chat-history" role="log" aria-label="消息记录">
          <button v-if="hasEarlier" type="button" class="reset btn-sm" :disabled="loading" @click="loadEarlier">加载更早消息</button>
          <p v-if="!history.length" class="hint">可以问问是否在售，或请对方发一张瑕疵近照。</p>
          <div v-for="message in history" :key="message.id" class="chat-message" :class="{ mine: message.senderId === session.user.id }">
            <small>{{ message.senderId === session.user.id ? '我' : '对方' }} · {{ formatTime(message.createdAt) }}</small>
            <div class="chat-bubble">
              <p v-if="message.body">{{ message.body }}</p>
              <a v-if="photos[message.id]" :href="photos[message.id]" target="_blank" rel="noopener" aria-label="打开聊天照片">
                <img :src="photos[message.id]" alt="聊天照片" />
              </a>
              <small v-else-if="message.hasPhoto">正在加载照片…</small>
            </div>
          </div>
        </div>
        <form class="chat-compose" @submit.prevent="send">
          <p class="hint">文字和图片发送前会经规则与 DeepSeek 审核。请勿分享银行卡号、微信号、收款码或引导站外交易。</p>
          <p v-if="error" class="error-banner" role="alert">{{ error }}</p>
          <div v-if="photo" class="photo-previews">
            <div><img :src="photo" alt="待发送图片" /><button type="button" class="reset btn-sm" :disabled="sending" @click="photo = ''">移除图片</button></div>
          </div>
          <textarea v-model="text" maxlength="1200" rows="3" :disabled="sending" aria-label="输入消息" placeholder="例如：电池健康多少？方便补一张边框近照吗？"></textarea>
          <div class="handoff-heading">
            <label class="secondary btn-sm chat-photo-button">
              {{ readingPhoto ? '正在处理…' : '添加图片' }}
              <input type="file" accept="image/jpeg,image/png,image/webp" aria-label="选择聊天图片" :disabled="sending || readingPhoto" @change="selectPhoto" />
            </label>
            <button type="submit" class="primary btn-sm" :disabled="sending || readingPhoto || !(text.trim() || photo)">
              {{ sending ? '审核中…' : '发送' }}
            </button>
          </div>
        </form>
      </section>
      <section v-else class="chat-room empty-state"><p>选一个对话开始沟通。</p></section>
    </div>
  </main>
</template>
