<script setup>
import DeviceArt from './DeviceArt.vue'
import { statusLabel, formatTime } from './market.js'
import { splitMoney, extractConditionBadge, extractModelBadge, extractCardSpecs } from './display.js'

defineProps({ item: Object, owned: Boolean, saved: Boolean, saveBusy: Boolean })
defineEmits(['detail', 'wishlist'])
</script>

<template>
  <article class="listing-card" :class="{ 'listing-owned': owned }" :data-listing-id="item.listingId">
    <img v-if="item.photoCount" class="listing-real-photo" :src="'/api/trade/photos/' + item.listingId + '/0'" alt="商品实拍" loading="lazy" />
    <DeviceArt v-else :category="item.category" variant="card" :condition-label="extractConditionBadge(item)" :spec-badge="extractModelBadge(item)" />
    <div class="listing-copy">
      <div class="listing-top-meta">
        <span class="status-badge" :class="item.status">{{ statusLabel(item.status) }}</span>
        <strong v-if="owned" class="owner-badge">我发布的</strong>
        <span v-if="formatTime(item.createdAt)" class="meta-time">{{ formatTime(item.createdAt) }}</span>
      </div>
      <h2>{{ item.title }}</h2>
      <div v-if="extractCardSpecs(item).length" class="spec-chips">
        <span v-for="(chip, index) in extractCardSpecs(item)" :key="index" class="spec-chip" :class="'tone-' + chip.tone">{{ chip.text }}</span>
      </div>
      <p class="listing-desc">{{ item.description }}</p>
      <div class="listing-bottom">
        <strong class="price-display">
          <span class="price-currency">¥</span>
          <span class="price-whole">{{ splitMoney(item.priceFen).whole }}</span>
          <span class="price-decimal">{{ splitMoney(item.priceFen).decimal }}</span>
        </strong>
        <div class="listing-card-actions">
          <button v-if="!owned && (item.status === 'ON_SALE' || saved)" type="button" class="secondary btn-sm wish-action"
            :aria-pressed="saved" :disabled="saveBusy" @click="$emit('wishlist', item)">
            <span aria-hidden="true">{{ saved ? '♥' : '♡' }}</span> {{ saved ? '已加入心愿清单' : '加入心愿清单' }}
          </button>
          <button type="button" class="secondary btn-sm" @click="$emit('detail', item.listingId)">查看详情</button>
        </div>
      </div>
    </div>
  </article>
</template>
