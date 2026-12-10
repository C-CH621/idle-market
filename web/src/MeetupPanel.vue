<script setup>
import { ref } from 'vue'
import { api } from './api.js'
import { formatTime } from './market.js'

const props = defineProps({ order: Object, session: Object })
const emit = defineEmits(['updated', 'expired'])
const editing = ref(false)
const busy = ref(false)
const error = ref('')
const place = ref('')
const at = ref('')
const note = ref('')
const version = ref(0)

function edit() {
  error.value = ''
  const meetup = props.order.meetup
  place.value = meetup?.place ?? ''
  note.value = meetup?.note ?? ''
  const date = meetup && new Date(meetup.at)
  at.value = date
    ? new Date(date - date.getTimezoneOffset() * 60000).toISOString().slice(0, 16)
    : ''
  version.value = meetup?.version ?? 0
  editing.value = true
}

async function send(accept = false) {
  const date = new Date(at.value)
  if (!accept && (Number.isNaN(date.getTime()) || date.getTime() <= Date.now()
    || date.getTime() >= Date.parse(props.order.expiresAt))) {
    error.value = '请选择订单到期前的未来面交时间。'
    return
  }
  busy.value = true
  error.value = ''
  try {
    const body = accept
      ? { version: props.order.meetup.version }
      : { version: version.value, at: date.toISOString(), place: place.value, note: note.value }
    const result = await api(`/api/trade/orders/${props.order.orderId}/meetup${accept ? '/accept' : ''}`, {
      method: 'POST', token: props.session.accessToken, body
    })
    editing.value = false
    emit('updated', result)
  } catch (err) {
    error.value = err.message
    if (err.status === 401) emit('expired')
  } finally {
    busy.value = false
  }
}
</script>

<template>
  <section class="handoff-panel" aria-label="面交安排">
    <div class="handoff-heading">
      <h3>面交安排</h3>
      <span v-if="order.status === 'PENDING' && order.expiresAt" class="hint">
        锁单至 {{ formatTime(order.expiresAt) }} · 到期自动释放
      </span>
    </div>
    <template v-if="order.meetup">
      <p><strong>{{ formatTime(order.meetup.at) }}</strong> · {{ order.meetup.place }}</p>
      <p v-if="order.meetup.note" class="handoff-note">{{ order.meetup.note }}</p>
      <p v-if="order.status === 'PENDING'" class="hint">
        {{ order.meetup.confirmed ? '双方已确认，见面验机后再确认成交。'
          : order.meetup.proposedBy === session.user.id ? '等对方确认面交安排。' : '对方已提出面交安排，请确认或提出新安排。' }}
      </p>
    </template>
    <p v-else class="hint">先和对方约好时间、地点，见面验机后再确认成交。</p>

    <template v-if="order.status === 'PENDING'">
      <form v-if="editing" class="handoff-form" @submit.prevent="send()">
        <label>面交时间 <input v-model="at" type="datetime-local" required /></label>
        <label>公共地点 <input v-model.trim="place" type="text" maxlength="160" required placeholder="例如：图书馆一楼入口" /></label>
        <label>备注（仅买卖双方可见）
          <textarea v-model.trim="note" rows="2" maxlength="240" placeholder="例如：请带充电线，到了在入口等"></textarea>
        </label>
        <div class="handoff-actions">
          <button class="primary btn-sm" type="submit" :disabled="busy">发送面交提议</button>
          <button class="secondary btn-sm" type="button" :disabled="busy" @click="editing = false">收起</button>
        </div>
      </form>
      <div v-else class="handoff-actions">
        <button v-if="order.meetup && !order.meetup.confirmed && order.meetup.proposedBy !== session.user.id"
          class="primary btn-sm" type="button" :disabled="busy" @click="send(true)">确认面交</button>
        <button class="secondary btn-sm" type="button" :disabled="busy" @click="edit">
          {{ order.meetup ? '提出新安排' : '约面交' }}
        </button>
      </div>
    </template>
    <p v-if="error" class="error-banner" role="alert">{{ error }}</p>
  </section>
</template>
