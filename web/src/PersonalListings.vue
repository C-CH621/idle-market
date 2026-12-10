<script setup>
import { computed, ref, watch } from 'vue'
import ListingCard from './ListingCard.vue'
import { api } from './api.js'

const props = defineProps({ kind: String, session: Object, revision: Number, pendingWishIds: Set })
const emit = defineEmits(['login', 'expired', 'detail', 'wishlist'])
const items = ref([])
const offset = ref(0)
const more = ref(false)
const status = ref('')
const loading = ref(false)
const error = ref('')
const pageSize = 20
const owned = computed(() => props.kind === 'mine')
let requestNumber = 0

async function load() {
  const request = ++requestNumber
  error.value = ''
  if (!props.session) {
    items.value = []
    loading.value = false
    return
  }
  loading.value = true
  try {
    const query = new URLSearchParams({ limit: pageSize, offset: offset.value })
    if (owned.value && status.value) query.set('status', status.value)
    const result = await api('/api/trade/' + (owned.value ? 'my-listings' : 'wishlist') + '?' + query, {
      token: props.session.accessToken
    })
    if (request !== requestNumber) return
    if (!result.items.length && offset.value > 0) {
      offset.value = Math.max(0, offset.value - pageSize)
      return
    }
    items.value = result.items
    more.value = result.more
  } catch (caught) {
    if (request !== requestNumber) return
    error.value = caught.message
    if (caught.status === 401) emit('expired')
  } finally {
    if (request === requestNumber) loading.value = false
  }
}

function filter(event) {
  status.value = event.target.value
  offset.value = 0
}

watch([() => props.session?.accessToken, () => props.revision, status, offset], load, { immediate: true })
</script>

<template>
  <main class="personal-listings">
    <div class="page-heading">
      <h1>{{ owned ? '我的闲置' : '心愿清单' }}</h1>
      <select v-if="owned && session" :value="status" aria-label="商品状态" @change="filter">
        <option value="">所有状态</option>
        <option value="ON_SALE">在售</option>
        <option value="LOCKED">已锁定</option>
        <option value="SOLD">已售</option>
        <option value="WITHDRAWN">已下架</option>
      </select>
    </div>
    <section v-if="!session" class="empty-state">
      <p>{{ owned ? '登录后查看你发布的商品。' : '登录后可以保存和查看心愿商品。' }}</p>
      <button type="button" class="primary btn-sm" @click="emit('login')">登录 / 注册</button>
    </section>
    <p v-else-if="error" class="error-banner" role="alert">{{ error }}</p>
    <p v-else-if="loading" class="hint" role="status">正在加载…</p>
    <section v-else-if="!items.length" class="empty-state">
      <p>{{ owned ? '这个状态下暂无你发布的商品。' : '还没有心愿商品。逛逛时可以把喜欢的商品加入这里。' }}</p>
    </section>
    <div v-else class="listing-grid">
      <ListingCard v-for="item in items" :key="item.listingId" :item="item" :owned="owned" :saved="!owned"
        :save-busy="pendingWishIds.has(item.listingId)" @detail="emit('detail', $event)" @wishlist="emit('wishlist', $event)" />
    </div>
    <div v-if="session && (offset || more)" class="pagination">
      <button class="secondary btn-sm" :disabled="!offset || loading" @click="offset -= pageSize">上一页</button>
      <span>第 {{ offset / pageSize + 1 }} 页</span>
      <button class="secondary btn-sm" :disabled="!more || loading" @click="offset += pageSize">下一页</button>
    </div>
  </main>
</template>
