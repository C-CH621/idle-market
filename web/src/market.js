export function yuanToFen(value) {
  const text = String(value).trim()
  if (!/^\d+(\.\d{1,2})?$/.test(text)) throw new Error('售价请填写最多两位小数的正数金额。')
  const [yuan, cents = ''] = text.split('.')
  const fen = BigInt(yuan) * 100n + BigInt(cents.padEnd(2, '0'))
  if (fen < 1n || fen > 100000000n) throw new Error('售价范围为 0.01–1000000.00 元。')
  return Number(fen)
}
export const money = fen => (fen / 100).toLocaleString('zh-CN', {minimumFractionDigits: 2, maximumFractionDigits: 2})
export const statusLabel = status => ({ON_SALE: '在售', LOCKED: '已锁定', SOLD: '已售', WITHDRAWN: '已下架', PENDING: '待确认', COMPLETED: '已完成', CANCELLED: '已取消'}[status] || status)
export function orderKey(storage, buyerId, listingId) {
  const name = `idle-order:${buyerId}:${listingId}`
  let key = storage.getItem(name)
  if (!key) { key = crypto.randomUUID(); storage.setItem(name, key) }
  return key
}
export const clearOrderKey = (storage, buyerId, listingId) => storage.removeItem(`idle-order:${buyerId}:${listingId}`)
export function formatTime(iso) {
  if (!iso) return ''
  const date = new Date(iso)
  if (Number.isNaN(date.getTime())) return ''
  return date.toLocaleString('zh-CN', {year: 'numeric', month: '2-digit', day: '2-digit', hour: '2-digit', minute: '2-digit', hourCycle: 'h23'})
}
