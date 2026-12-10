<script setup>
import { ref, watch, onMounted, onBeforeUnmount } from 'vue'
import PublishForm from './PublishForm.vue'
import DeviceArt from './DeviceArt.vue'
import AdvisorDrawer from './AdvisorDrawer.vue'
import MeetupPanel from './MeetupPanel.vue'
import ChatPage from './ChatPage.vue'
import ListingCard from './ListingCard.vue'
import PersonalListings from './PersonalListings.vue'
import { requestAssistance, referenceYuan } from './assistance.js'
import { api } from './api.js'
import { statusLabel, orderKey, clearOrderKey, formatTime, yuanToFen } from './market.js'
import {
  splitMoney,
  categoryLabel,
  hasActualDefect,
  extractConditionBadge,
  extractModelBadge
} from './display.js'

const views = ['browse', 'publish', 'orders', 'messages', 'mine', 'wishlist', 'auth']
const view = ref(views.includes(location.hash.slice(1)) ? location.hash.slice(1) : 'browse')
const session = ref(null)
try { session.value = JSON.parse(sessionStorage.getItem('idle-session') || 'null') } catch { sessionStorage.removeItem('idle-session') }
if (session.value?.expiresAt <= Date.now()) { session.value = null; sessionStorage.removeItem('idle-session') }

const authMode = ref('login')
const username = ref('')
const password = ref('')
const returnView = ref('browse')
const notice = ref('')
const failure = ref('')
const busy = ref(false)
const listBusy = ref(false)
const ordersBusy = ref(false)
const unreadMessages = ref(false)
const savedWishIds = ref(new Set())
const pendingWishIds = ref(new Set())
const personalRevision = ref(0)
let wishlistRequest = 0
let unreadRequest = 0
let unreadTimer
let pendingWish = null

const keyword = ref('')
const category = ref('')
const activeKeyword = ref('')
const activeCategory = ref('')
const items = ref([])
const total = ref(0)
const detail = ref(null)
const detailQuote = ref(null)
const detailQuoteBusy = ref(false)
const detailQuoteError = ref('')
const activePhoto = ref(0)
const sellerEdit = ref(null)
const sellerError = ref('')
const advisorOpen = ref(false)
const orders = ref([])
const initialConversation = ref(null)
let pendingChatListing = null
const offset = ref(0)
const ordersOffset = ref(0)
const pageSize = 20
const copiedKey = ref('')

let searchRequest = 0
let detailRequest = 0
let copyTimer = null

function navigate(next) {
  if (detail.value || view.value !== next) closeDetail()
  if (next !== 'browse') advisorOpen.value = false
  view.value = next
  location.hash = next
  failure.value = ''
  if (next === 'browse') search()
  if (next === 'orders' && session.value) loadOrders()
}

function hashChanged() {
  const next = location.hash.slice(1)
  if (views.includes(next) && next !== view.value) navigate(next)
}

function closeDetail() {
  detailRequest++
  detail.value = null
  detailQuote.value = null
  detailQuoteError.value = ''
  detailQuoteBusy.value = false
}

function openAdvisor() {
  if (detail.value) closeDetail()
  advisorOpen.value = true
}

async function openFromAdvisor(listingId) {
  advisorOpen.value = false
  await openDetail(listingId)
}

function handleKeydown(event) {
  if (event.key === 'Escape') {
    if (advisorOpen.value) advisorOpen.value = false
    else if (detail.value) closeDetail()
  }
}

async function copyId(value, key) {
  if (!value) return
  try {
    await navigator.clipboard?.writeText(value)
  } catch {
    // Fallback ignored in restricted environments; visual acknowledgement still stays non-blocking.
  }
  copiedKey.value = key
  clearTimeout(copyTimer)
  copyTimer = setTimeout(() => {
    if (copiedKey.value === key) copiedKey.value = ''
  }, 1800)
}

function login(next = view.value) {
  returnView.value = next === 'auth' ? 'browse' : next
  navigate('auth')
}

function logout() {
  session.value = null
  sessionStorage.removeItem('idle-session')
  orders.value = []
  initialConversation.value = null
  pendingChatListing = null
  pendingWish = null
  detailRequest++
  detail.value = null
  advisorOpen.value = false
  navigate('browse')
  notice.value = '已退出当前账号。'
}

function expired() {
  session.value = null
  initialConversation.value = null
  sessionStorage.removeItem('idle-session')
  login(view.value)
  failure.value = '登录已过期，请重新登录。'
}

function showError(error) {
  failure.value = error.message
  if (error.status === 401) expired()
}

async function authenticate() {
  busy.value = true
  failure.value = ''
  notice.value = ''
  try {
    const body = { username: username.value, password: password.value }
    if (authMode.value === 'register') await api('/api/auth/register', { method: 'POST', body })
    const data = await api('/api/auth/login', { method: 'POST', body })
    session.value = { ...data, expiresAt: Date.now() + data.expiresIn * 1000 }
    sessionStorage.setItem('idle-session', JSON.stringify(session.value))
    password.value = ''
    notice.value = `已登录：${data.user.username}`
    if (pendingChatListing) {
      const listingId = pendingChatListing
      pendingChatListing = null
      await startChat(listingId)
    } else {
      navigate(returnView.value)
      if (pendingWish) {
        const item = pendingWish
        pendingWish = null
        await toggleWish(item, false)
      }
    }
  } catch (error) {
    failure.value = error.message
  } finally {
    busy.value = false
  }
}

async function search(reset = false) {
  if (reset) {
    activeCategory.value = category.value
    activeKeyword.value = keyword.value
    offset.value = 0
  }
  const request = ++searchRequest
  listBusy.value = true
  try {
    const params = new URLSearchParams({
      category: activeCategory.value,
      keyword: activeKeyword.value,
      limit: pageSize,
      offset: offset.value
    })
    const data = await api(`/api/trade/listings?${params}`)
    if (request === searchRequest) {
      items.value = data.items
      total.value = typeof data.total === 'number' ? data.total : data.items.length
    }
  } catch (error) {
    if (request === searchRequest) showError(error)
  } finally {
    if (request === searchRequest) listBusy.value = false
  }
}

async function openDetail(id) {
  const currentView = view.value
  const request = ++detailRequest
  try {
    const data = await api(`/api/trade/listings/${id}`)
    if (request === detailRequest && view.value === currentView) {
      detail.value = data
      activePhoto.value = 0
      sellerEdit.value = null
      sellerError.value = ''
      detailQuote.value = null
      detailQuoteError.value = ''
      detailQuoteBusy.value = false
    }
  } catch (error) {
    if (request === detailRequest) showError(error)
  }
}

async function startChat(listingId) {
  if (!session.value) {
    pendingChatListing = listingId
    login('messages')
    return
  }
  busy.value = true
  failure.value = ''
  try {
    initialConversation.value = await api('/api/trade/chat/conversations', {
      method: 'POST', token: session.value.accessToken, body: { listingId }
    })
    navigate('messages')
  } catch (error) {
    if (view.value === 'auth') navigate('messages')
    showError(error)
  } finally {
    busy.value = false
  }
}

function openConversationListing(id) {
  navigate('browse')
  openDetail(id)
}

function isOwn(item) {
  return item.sellerId === session.value?.user.id
}

async function refreshUnread() {
  const version = ++unreadRequest
  const token = session.value?.accessToken
  if (!token || document.hidden) return
  try {
    const result = await api('/api/trade/chat/unread', { token, timeoutMs: 3000 })
    if (version === unreadRequest && token === session.value?.accessToken) unreadMessages.value = result.unread === true
  } catch (error) {
    if (version === unreadRequest && error.status === 401) unreadMessages.value = false
  }
}

async function refreshWishStatus() {
  const version = ++wishlistRequest
  const token = session.value?.accessToken
  const ids = [...new Set([
    ...items.value.filter(item => !isOwn(item)).map(item => item.listingId),
    ...(detail.value && !isOwn(detail.value) ? [detail.value.listingId] : [])
  ])]
  if (!token || !ids.length) return
  try {
    const saved = await api('/api/trade/wishlist/status?' + new URLSearchParams({ ids: ids.join(',') }), { token })
    if (version !== wishlistRequest || token !== session.value?.accessToken) return
    const savedNow = new Set(saved)
    const next = new Set(savedWishIds.value)
    for (const id of ids) {
      if (pendingWishIds.value.has(id)) continue
      if (savedNow.has(id)) next.add(id)
      else next.delete(id)
    }
    savedWishIds.value = next
  } catch {
    // Keep the last known state until the next successful refresh.
  }
}

async function toggleWish(item, remove = savedWishIds.value.has(item.listingId)) {
  const token = session.value?.accessToken
  if (!token) {
    pendingWish = item
    login(view.value)
    return
  }
  const id = item.listingId
  if (isOwn(item) || pendingWishIds.value.has(id)) return
  const pending = pendingWishIds.value
  pending.add(id)
  wishlistRequest++
  try {
    await api('/api/trade/wishlist/' + encodeURIComponent(id), { method: remove ? 'DELETE' : 'PUT', token })
    if (token !== session.value?.accessToken) return
    if (remove) savedWishIds.value.delete(id)
    else savedWishIds.value.add(id)
    personalRevision.value++
    notice.value = remove ? '已移出心愿清单。' : '已加入心愿清单。'
  } catch (error) {
    if (token === session.value?.accessToken) showError(error)
  } finally {
    pending.delete(id)
    if (token === session.value?.accessToken) void refreshWishStatus()
  }
}

watch(() => session.value?.accessToken, () => {
  unreadMessages.value = false
  savedWishIds.value = new Set()
  pendingWishIds.value = new Set()
  void refreshUnread()
  void refreshWishStatus()
}, { flush: 'sync' })
watch([items, detail], refreshWishStatus)

function photoUrl(listing, slot = 0) {
  return "/api/trade/photos/" + encodeURIComponent(listing.listingId) + "/" + slot
}

async function checkDetailPrice() {
  if (!session.value) { login('browse'); return }
  const listing = detail.value
  detailQuoteBusy.value = true
  detailQuoteError.value = ''
  try {
    const { category, catalogVersion, skuId, selections } = listing
    const result = await requestAssistance('quotes', { category, catalogVersion, skuId, selections }, session.value.accessToken)
    if (detail.value === listing) detailQuote.value = result
  } catch (error) {
    if (detail.value === listing) detailQuoteError.value = error.message
    if (error.status === 401) expired()
  } finally {
    if (detail.value === listing) detailQuoteBusy.value = false
  }
}

function beginSellerEdit() {
  const { title, description, priceFen } = detail.value
  sellerEdit.value = { title, description, price: (priceFen / 100).toFixed(2) }
  sellerError.value = ''
}

async function saveListing(withdraw = false) {
  const listing = detail.value
  if (withdraw && !window.confirm('确认下架这件商品？它将从在售列表移除。')) return
  busy.value = true
  sellerError.value = ''
  try {
    const base = '/api/trade/listings/' + encodeURIComponent(listing.listingId)
    const body = withdraw ? undefined : {
      title: sellerEdit.value.title,
      description: sellerEdit.value.description,
      priceFen: yuanToFen(sellerEdit.value.price)
    }
    const updated = await api(base + (withdraw ? '/withdraw' : ''), {
      method: withdraw ? 'POST' : 'PATCH', token: session.value.accessToken, body
    })
    if (detail.value === listing) {
      detail.value = updated
      sellerEdit.value = null
    }
    personalRevision.value++
    if (view.value === 'browse') await search()
  } catch (error) {
    if (detail.value === listing) sellerError.value = error.message
    if (error.status === 401) expired()
  } finally {
    busy.value = false
  }
}

function updateMeetup(result) {
  orders.value = orders.value.map(order => order.orderId === result.orderId ? result : order)
}

async function published(data) {
  notice.value = `发布成功，商品 ID：${data.listingId}`
  category.value = ''
  keyword.value = ''
  activeCategory.value = ''
  activeKeyword.value = ''
  offset.value = 0
  navigate('browse')
  await openDetail(data.listingId)
}

async function buy() {
  if (!session.value) {
    login('browse')
    return
  }
  busy.value = true
  failure.value = ''
  try {
    const listing = detail.value
    const result = await api('/api/trade/orders', {
      method: 'POST',
      token: session.value.accessToken,
      headers: { 'Idempotency-Key': orderKey(sessionStorage, session.value.user.id, listing.listingId) },
      body: { listingId: listing.listingId, expectedPriceFen: listing.priceFen }
    })
    if (result.status === 'CANCELLED') {
      clearOrderKey(sessionStorage, session.value.user.id, listing.listingId)
      notice.value = '上次订单已取消，已准备新的购买请求；再次点击下单可重新购买。'
    } else {
      notice.value = `订单已创建，订单 ID：${result.orderId}`
      detail.value = null
      navigate('orders')
    }
  } catch (error) {
    if (error.network || error.timeout) failure.value = `${error.message}再次点击下单会自动沿用本次防重请求。`
    else showError(error)
    if (error.status === 409 && detail.value) {
      await openDetail(detail.value.listingId)
      search()
    }
  } finally {
    busy.value = false
  }
}

async function loadOrders(reset = false) {
  if (!session.value) return
  if (reset) ordersOffset.value = 0
  ordersBusy.value = true
  try {
    orders.value = (
      await api(`/api/trade/orders?limit=${pageSize}&offset=${ordersOffset.value}`, {
        token: session.value.accessToken
      })
    ).items
  } catch (error) {
    showError(error)
  } finally {
    ordersBusy.value = false
  }
}

async function transition(order, action) {
  busy.value = true
  failure.value = ''
  try {
    const result = await api(`/api/trade/orders/${order.orderId}/${action}`, {
      method: 'POST',
      token: session.value.accessToken
    })
    if (action === 'cancel') clearOrderKey(sessionStorage, session.value.user.id, order.listingId)
    notice.value = `订单 ${result.orderId}：${statusLabel(result.status)}`
    await loadOrders()
  } catch (error) {
    showError(error)
  } finally {
    busy.value = false
  }
}

onMounted(() => {
  window.addEventListener('hashchange', hashChanged)
  window.addEventListener('keydown', handleKeydown)
  window.addEventListener('focus', refreshUnread)
  document.addEventListener('visibilitychange', refreshUnread)
  void refreshUnread()
  unreadTimer = setInterval(refreshUnread, 4000)
  search()
  if (view.value === 'orders') loadOrders()
})

onBeforeUnmount(() => {
  window.removeEventListener('hashchange', hashChanged)
  window.removeEventListener('keydown', handleKeydown)
  window.removeEventListener('focus', refreshUnread)
  document.removeEventListener('visibilitychange', refreshUnread)
  clearInterval(unreadTimer)
  clearTimeout(copyTimer)
})
</script>

<template>
  <div class="app-root">
    <header class="site-header">
      <div class="topbar">
        <a class="wordmark" href="#browse" @click.prevent="navigate('browse')">
          <span class="wordmark-mark" aria-hidden="true">拾</span>
          <span class="wordmark-title">拾闲</span>
          <span class="wordmark-divider" aria-hidden="true"></span>
          <span class="wordmark-sub">二手数码交易</span>
        </a>

        <nav class="main-nav" aria-label="主导航">
          <button type="button" :class="{ active: view === 'browse' }" @click="navigate('browse')" data-testid="nav-browse">
            逛逛好物
          </button>
          <button type="button" :class="{ active: view === 'publish' }" @click="navigate('publish')" data-testid="nav-publish">
            发布闲置
          </button>
          <button type="button" :class="{ active: view === 'orders' }" @click="navigate('orders')" data-testid="nav-orders">
            我的订单
          </button>
          <button type="button" :class="{ active: view === 'mine' }" @click="navigate('mine')" data-testid="nav-mine">我的闲置</button>
          <button type="button" :class="{ active: view === 'wishlist' }" @click="navigate('wishlist')" data-testid="nav-wishlist">心愿清单</button>
        </nav>

        <div class="account">
          <button type="button" class="message-nav reset btn-sm" :class="{ active: view === 'messages' }"
            :aria-label="unreadMessages ? '消息，有未读消息' : '消息'" @click="navigate('messages')" data-testid="nav-messages">
            消息<span v-if="unreadMessages" class="unread-dot" aria-hidden="true" data-testid="unread-dot"></span>
          </button>
          <template v-if="session">
            <span class="user-pill">
              <span class="user-dot" aria-hidden="true"></span>
              <span class="user-name" data-testid="current-user">{{ session.user.username }}</span>
            </span>
            <button type="button" class="reset btn-sm" @click="logout" data-testid="logout">退出</button>
          </template>
          <button v-else type="button" class="secondary btn-sm" @click="login()" data-testid="nav-login">
            登录 / 注册
          </button>
        </div>
      </div>
    </header>

    <div class="app-shell">
      <div v-if="notice || failure" class="feedback-stack">
        <div v-if="notice" class="success-banner" role="status" data-testid="notice">
          <span class="banner-body">
            <span class="banner-icon" aria-hidden="true">✓</span>
            <span>{{ notice }}</span>
          </span>
          <button type="button" class="banner-dismiss" aria-label="关闭提示" @click="notice = ''">×</button>
        </div>
        <div v-if="failure" class="error-banner" role="alert">
          <span class="banner-body">
            <span class="banner-icon" aria-hidden="true">!</span>
            <span>{{ failure }}</span>
          </span>
          <button type="button" class="banner-dismiss" aria-label="关闭错误提示" @click="failure = ''">×</button>
        </div>
      </div>

      <!-- Auth View -->
      <section v-if="view === 'auth'" class="auth-page">
        <div class="auth-card form-card">
          <div class="auth-head">
            <h1>{{ authMode === 'login' ? '登录拾闲' : '注册账号' }}</h1>
            <p>{{ authMode === 'login' ? '输入账号密码以发布闲置、下单或管理订单。' : '创建新账号并立即登录当前浏览器会话。' }}</p>
          </div>
          <form @submit.prevent="authenticate" class="auth-form">
            <div class="field-group">
              <label for="username">用户名</label>
              <input
                id="username"
                v-model="username"
                autocomplete="username"
                pattern="[A-Za-z0-9_]{3,40}"
                minlength="3"
                maxlength="40"
                required
                placeholder="3–40 位字母、数字或下划线"
              />
            </div>
            <div class="field-group">
              <label for="password">密码</label>
              <input
                id="password"
                v-model="password"
                type="password"
                :autocomplete="authMode === 'login' ? 'current-password' : 'new-password'"
                minlength="10"
                required
                placeholder="至少 10 个字符"
              />
            </div>
            <div class="auth-actions">
              <button class="primary" :disabled="busy" data-testid="auth-submit">
                {{ busy ? '请稍候…' : authMode === 'login' ? '登录' : '注册并登录' }}
              </button>
              <button
                type="button"
                class="reset"
                @click="authMode = authMode === 'login' ? 'register' : 'login'; failure = ''"
                data-testid="auth-switch"
              >
                {{ authMode === 'login' ? '还没有账号？注册' : '已有账号？登录' }}
              </button>
            </div>
          </form>
        </div>
      </section>

      <!-- Publish View -->
      <KeepAlive>
        <PublishForm
          v-if="view === 'publish'"
          :session="session"
          @login="login('publish')"
          @expired="expired"
          @published="published"
        />
      </KeepAlive>

      <!-- Browse View -->
      <main v-if="view === 'browse'" class="browse-page">
        <div class="browse-header">
          <h1>在售数码</h1>
          <div class="browse-header-right">
            <div class="browse-meta">
              <span v-if="!listBusy" class="count-pill" data-testid="listing-count">共 {{ total }} 件</span>
            </div>
            <button
              type="button"
              class="advisor-trigger btn-sm"
              @click="openAdvisor"
              data-testid="open-advisor"
            >
              <svg class="advisor-trigger-icon" viewBox="0 0 20 20" fill="none" aria-hidden="true">
                <path d="M10 2.5L11.9 7.8L17.2 9.7L11.9 11.6L10 16.9L8.1 11.6L2.8 9.7L8.1 7.8L10 2.5Z" stroke="currentColor" stroke-width="1.5" stroke-linejoin="round" />
              </svg>
              <span>AI 选机顾问</span>
            </button>
          </div>
        </div>

        <form class="search-bar" @submit.prevent="search(true)">
          <select v-model="category" aria-label="搜索品类">
            <option value="">全部品类</option>
            <option value="phone">手机</option>
            <option value="laptop">笔记本</option>
            <option value="pad">平板</option>
          </select>
          <div class="search-input-wrap">
            <svg class="search-icon" viewBox="0 0 20 20" fill="none" aria-hidden="true">
              <circle cx="9" cy="9" r="5.8" stroke="currentColor" stroke-width="1.6" />
              <line x1="13.5" y1="13.5" x2="17" y2="17" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" />
            </svg>
            <input v-model="keyword" aria-label="搜索关键字" placeholder="搜索机型、标题或商品说明" maxlength="100" />
          </div>
          <button class="primary" :disabled="listBusy" data-testid="search-submit">搜索</button>
        </form>

        <!-- Loading Skeleton Grid -->
        <div v-if="listBusy" class="listing-grid" role="status" aria-label="正在加载商品列表">
          <div v-for="n in 6" :key="n" class="skeleton-card" aria-hidden="true">
            <div class="skeleton-block skeleton-stage"></div>
            <div class="skeleton-body">
              <div class="skeleton-block skeleton-line w-40"></div>
              <div class="skeleton-block skeleton-line h-22 w-85"></div>
              <div class="skeleton-block skeleton-line w-65"></div>
              <div class="skeleton-block skeleton-line w-40"></div>
            </div>
          </div>
        </div>

        <!-- Product Card Grid -->
        <div v-else-if="items.length" class="listing-grid">
          <ListingCard v-for="item in items" :key="item.listingId" :item="item" :owned="isOwn(item)"
            :saved="savedWishIds.has(item.listingId)" :save-busy="pendingWishIds.has(item.listingId)"
            @detail="openDetail" @wishlist="toggleWish" />
        </div>

        <div v-else class="empty-state">
          <p>暂无匹配的在售商品，请尝试切换品类或调整搜索关键词。</p>
          <button
            v-if="activeCategory || activeKeyword"
            type="button"
            class="secondary btn-sm"
            @click="category = ''; keyword = ''; search(true)"
          >
            重置筛选条件
          </button>
        </div>

        <div class="pagination">
          <button
            type="button"
            class="secondary btn-sm"
            :disabled="offset === 0 || listBusy"
            @click="offset = Math.max(0, offset - pageSize); search()"
          >
            上一页
          </button>
          <span class="page-indicator">第 {{ Math.floor(offset / pageSize) + 1 }} / {{ Math.max(1, Math.ceil(total / pageSize)) }} 页</span>
          <button
            type="button"
            class="secondary btn-sm"
            :disabled="offset + pageSize >= total || items.length < pageSize || listBusy"
            @click="offset += pageSize; search()"
          >
            下一页
          </button>
        </div>

        <!-- Slide-over Buyer AI Advisor Drawer -->
        <AdvisorDrawer
          :open="advisorOpen"
          :session="session"
          :initial-category="category"
          @close="advisorOpen = false"
          @login="advisorOpen = false; login('browse')"
          @expired="advisorOpen = false; expired()"
          @select-listing="openFromAdvisor"
        />
      </main>

      <PersonalListings v-if="view === 'mine' || view === 'wishlist'" :key="view" :kind="view" :session="session"
        :revision="personalRevision" :pending-wish-ids="pendingWishIds" @login="login(view)" @expired="expired"
        @detail="openDetail" @wishlist="toggleWish($event, true)" />

        <!-- Slide-over Listing Detail Drawer -->
        <div v-if="detail" class="drawer-backdrop" @click.self="closeDetail">
          <section
            class="detail-drawer"
            role="dialog"
            aria-modal="true"
            aria-label="商品详情"
            data-testid="listing-detail"
          >
            <div class="drawer-header">
              <div class="drawer-header-left">
                <span class="status-badge" :class="detail.status">{{ statusLabel(detail.status) }}</span>
                <span class="drawer-category-tag">{{ categoryLabel(detail.category) }}</span>
                <strong v-if="isOwn(detail)" class="owner-badge">我发布的</strong>
              </div>
              <button type="button" class="reset btn-sm" @click="closeDetail">收起详情 ×</button>
            </div>

            <div class="drawer-body">
              <div v-if="detail.photoCount" class="listing-gallery">
                <img class="listing-gallery-main" :src="photoUrl(detail, activePhoto)" :alt="'商品实拍 ' + (activePhoto + 1)" />
                <div v-if="detail.photoCount > 1" class="listing-gallery-thumbs">
                  <button v-for="slot in detail.photoCount" :key="slot" type="button"
                    :aria-pressed="activePhoto === slot - 1" :aria-label="'查看实拍 ' + slot" @click="activePhoto = slot - 1">
                    <img :src="photoUrl(detail, slot - 1)" alt="" loading="lazy" />
                  </button>
                </div>
              </div>
              <DeviceArt
                v-else
                :category="detail.category"
                variant="drawer"
                :condition-label="extractConditionBadge(detail)"
                :spec-badge="extractModelBadge(detail)"
              />

              <div class="drawer-title-block">
                <h2>{{ detail.title }}</h2>
                <div class="price-display price-lg">
                  <span class="price-currency">¥</span>
                  <span class="price-whole">{{ splitMoney(detail.priceFen).whole }}</span>
                  <span class="price-decimal">{{ splitMoney(detail.priceFen).decimal }}</span>
                </div>
              </div>

              <div v-if="detail.optionLabels && Object.keys(detail.optionLabels).length">
                <h3 class="drawer-section-title">参数与成色快照</h3>
                <dl class="snapshot">
                  <div
                    v-for="(field, id) in detail.optionLabels"
                    :key="id"
                    class="snapshot-item"
                    :class="{ 'is-defect': hasActualDefect(id, field) }"
                  >
                    <dt>{{ field.label }}</dt>
                    <dd>{{ field.options.map(o => o.label).join('、') }}</dd>
                  </div>
                </dl>
              </div>

              <div>
                <h3 class="drawer-section-title">卖家说明</h3>
                <div class="detail-description-box">
                  <p class="description">{{ detail.description }}</p>
                </div>
              </div>

              <section v-if="session?.user.id === detail.sellerId && detail.status === 'ON_SALE'" class="handoff-panel" aria-label="管理商品">
                <h3>管理这件商品</h3>
                <form v-if="sellerEdit" class="handoff-form" @submit.prevent="saveListing()">
                  <label>标题 <input v-model.trim="sellerEdit.title" maxlength="160" required /></label>
                  <label>描述 <textarea v-model.trim="sellerEdit.description" maxlength="10000" rows="4" required></textarea></label>
                  <label>价格（元） <input v-model.trim="sellerEdit.price" inputmode="decimal" required /></label>
                  <div class="handoff-actions">
                    <button type="submit" class="primary btn-sm" :disabled="busy">保存修改</button>
                    <button type="button" class="secondary btn-sm" :disabled="busy" @click="sellerEdit = null">取消修改</button>
                  </div>
                </form>
                <div v-else class="handoff-actions">
                  <button type="button" class="secondary btn-sm" :disabled="busy" @click="beginSellerEdit">改价或修改描述</button>
                  <button type="button" class="reset btn-sm" :disabled="busy" @click="saveListing(true)">下架商品</button>
                </div>
                <p v-if="sellerError" class="error-banner" role="alert">{{ sellerError }}</p>
              </section>

              <section class="handoff-panel" aria-label="商品估价与验机">
                <div class="handoff-heading">
                  <h3>这件值多少钱？</h3>
                  <button class="secondary btn-sm" type="button" :disabled="detailQuoteBusy" @click="checkDetailPrice">
                    {{ detailQuoteBusy ? '正在核对行情…' : 'AI 帮我估价' }}
                  </button>
                </div>
                <p v-if="detailQuoteError" class="error-banner" role="alert">{{ detailQuoteError }}</p>
                <template v-if="detailQuote">
                  <p v-if="detailQuote.quote?.medianFen != null">
                    <strong>{{ detailQuote.quote.source === 'SIMULATED' ? '模拟行情' : '成交样本' }}中位价 ¥{{ referenceYuan(detailQuote.quote.medianFen) }}</strong>
                    · {{ detailQuote.quote.count }} 条 · {{ detailQuote.quote.asOf }}
                  </p>
                  <p v-else class="hint">这组配置的参考样本不足。</p>
                  <p>{{ detailQuote.explanation }}</p>
                </template>
                <details>
                  <summary>面交验机要点</summary>
                  <ul>
                    <li>对照详情确认实际机型、容量和所列配件。</li>
                    <li v-for="(field, id) in detail.optionLabels" v-show="hasActualDefect(id, field)" :key="id">
                      现场验证{{ field.label }}：{{ field.options.map(option => option.label).join('、') }}。
                    </li>
                    <li>开机检查屏幕、充电、网络及账号退出状态，确认无误后再成交。</li>
                  </ul>
                </details>
              </section>

              <div class="meta-record">
                <div class="meta-row">
                  <span class="meta-key">商品 ID</span>
                  <span class="meta-val">
                    <span>{{ detail.listingId }}</span>
                    <button
                      type="button"
                      class="copy-btn"
                      @click="copyId(detail.listingId, 'detail-id')"
                    >
                      {{ copiedKey === 'detail-id' ? '已复制' : '复制 ID' }}
                    </button>
                  </span>
                </div>
                <div class="meta-row">
                  <span class="meta-key">字典版本</span>
                  <span class="meta-val">{{ detail.catalogVersion }}</span>
                </div>
                <div class="meta-row">
                  <span class="meta-key">卖家 ID</span>
                  <span class="meta-val">{{ detail.sellerId }}</span>
                </div>
                <div v-if="formatTime(detail.createdAt)" class="meta-row">
                  <span class="meta-key">发布时间</span>
                  <span class="meta-val meta-time">{{ formatTime(detail.createdAt) }}</span>
                </div>
              </div>
            </div>

            <div class="drawer-footer">
              <div class="drawer-footer-price">
                <span class="drawer-footer-label">一口价</span>
                <strong class="price-display">
                  <span class="price-currency">¥</span>
                  <span class="price-whole">{{ splitMoney(detail.priceFen).whole }}</span>
                  <span class="price-decimal">{{ splitMoney(detail.priceFen).decimal }}</span>
                </strong>
              </div>
              <button v-if="!isOwn(detail) && (detail.status === 'ON_SALE' || savedWishIds.has(detail.listingId))"
                type="button" class="secondary btn-sm wish-action" :aria-pressed="savedWishIds.has(detail.listingId)"
                :disabled="pendingWishIds.has(detail.listingId)" @click="toggleWish(detail)">
                {{ savedWishIds.has(detail.listingId) ? '已加入心愿清单' : '加入心愿清单' }}
              </button>
              <button v-if="detail.status === 'ON_SALE' && session?.user.id !== detail.sellerId"
                type="button" class="secondary" :disabled="busy" @click="startChat(detail.listingId)" data-testid="start-chat">
                聊一聊
              </button>
              <button
                type="button"
                class="primary"
                :disabled="busy || detail.status !== 'ON_SALE' || session?.user.id === detail.sellerId"
                @click="buy"
                data-testid="buy-submit"
              >
                {{
                  session?.user.id === detail.sellerId
                    ? '这是你发布的商品'
                    : busy
                      ? '正在下单…'
                      : detail.status !== 'ON_SALE'
                        ? statusLabel(detail.status)
                        : '按此价格下单'
                }}
              </button>
            </div>
          </section>
        </div>

      <ChatPage v-if="view === 'messages'" :session="session" :initial-conversation="initialConversation"
        @login="login('messages')" @expired="expired" @listing="openConversationListing" @read="refreshUnread" />

      <main v-if="view === 'orders'" class="orders-page">
        <div class="page-heading">
          <div>
            <h1>我的订单</h1>
          </div>
          <button
            v-if="session"
            type="button"
            class="secondary btn-sm"
            @click="loadOrders(true)"
            :disabled="ordersBusy"
            data-testid="refresh-orders"
          >
            刷新订单
          </button>
        </div>

        <div v-if="!session" class="empty-state">
          <p>登录后查看买入与卖出的订单记录。</p>
          <button type="button" class="primary" @click="login('orders')">去登录</button>
        </div>

        <template v-else>
          <!-- Order Skeletons -->
          <div v-if="ordersBusy" role="status" aria-label="正在加载订单">
            <div v-for="n in 3" :key="n" class="skeleton-order" aria-hidden="true">
              <div class="skeleton-block skeleton-line w-40"></div>
              <div class="skeleton-block skeleton-line h-22 w-65"></div>
              <div class="skeleton-block skeleton-line w-85"></div>
            </div>
          </div>

          <div v-else-if="!orders.length" class="empty-state">
            <p>暂无订单记录，去在售数码列表挑选商品吧。</p>
            <button type="button" class="secondary btn-sm" @click="navigate('browse')">浏览在售商品</button>
          </div>

          <div v-else class="orders-list">
            <article v-for="order in orders" :key="order.orderId" class="order-card" :data-order-id="order.orderId">
              <div class="order-header">
                <div class="order-header-left">
                  <span class="role-pill" :class="order.buyerId === session.user.id ? 'buyer' : 'seller'">
                    {{ order.buyerId === session.user.id ? '我买入的' : '我卖出的' }}
                  </span>
                  <span v-if="formatTime(order.createdAt)" class="meta-time">{{ formatTime(order.createdAt) }}</span>
                </div>
                <strong class="status-badge" :class="order.status">{{ statusLabel(order.status) }}</strong>
              </div>

              <div class="order-main">
                <h2>{{ order.title }}</h2>
                <strong class="price-display">
                  <span class="price-currency">¥</span>
                  <span class="price-whole">{{ splitMoney(order.priceFen).whole }}</span>
                  <span class="price-decimal">{{ splitMoney(order.priceFen).decimal }}</span>
                </strong>
              </div>

              <div class="order-meta-bar">
                <p class="identifier">
                  订单 ID：{{ order.orderId }}
                  <button
                    type="button"
                    class="copy-btn"
                    @click="copyId(order.orderId, `ord-${order.orderId}`)"
                  >
                    {{ copiedKey === `ord-${order.orderId}` ? '已复制' : '复制' }}
                  </button>
                </p>
                <p class="identifier">商品 ID：{{ order.listingId }}</p>
                <p class="identifier">买家：{{ order.buyerId }}</p>
                <p class="identifier">卖家：{{ order.sellerId }}</p>
              </div>

              <MeetupPanel v-if="order.status === 'PENDING' || order.meetup"
                :order="order" :session="session" @updated="updateMeetup" @expired="expired" />

              <div class="order-footer">
                <div v-if="order.status === 'PENDING'" class="order-actions">
                  <button
                    v-if="order.buyerId === session.user.id"
                    type="button"
                    class="primary btn-sm"
                    @click="transition(order, 'complete')"
                    :disabled="busy"
                    data-testid="order-complete"
                  >
                    确认成交
                  </button>
                  <button
                    type="button"
                    class="secondary btn-sm"
                    @click="transition(order, 'cancel')"
                    :disabled="busy"
                    data-testid="order-cancel"
                  >
                    取消订单
                  </button>
                </div>
                <p v-else class="hint">
                  {{ order.status === 'COMPLETED' ? '交易已完成，商品已售出。'
                    : order.expiredAt ? '订单已超时，商品已恢复在售。' : '订单已取消，历史记录已保留。' }}
                </p>
              </div>
            </article>
          </div>

          <div class="pagination">
            <button
              type="button"
              class="secondary btn-sm"
              :disabled="ordersOffset === 0 || ordersBusy"
              @click="ordersOffset = Math.max(0, ordersOffset - pageSize); loadOrders()"
            >
              上一页
            </button>
            <span class="page-indicator">第 {{ ordersOffset / pageSize + 1 }} 页</span>
            <button
              type="button"
              class="secondary btn-sm"
              :disabled="orders.length < pageSize || ordersBusy"
              @click="ordersOffset += pageSize; loadOrders()"
            >
              下一页
            </button>
          </div>
        </template>
      </main>
    </div>

    <footer class="site-footer">
      <span>拾闲 · 二手数码交易平台</span>
      <span>手机 · 笔记本 · 平板</span>
    </footer>
  </div>
</template>
