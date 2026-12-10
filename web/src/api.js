export async function api(path, {method = 'GET', token, body, headers = {}, timeoutMs = 10000} = {}) {
  let response, data
  const controller = new AbortController(), timeout = setTimeout(() => controller.abort(), timeoutMs)
  try {
    response = await fetch(path, {method, signal: controller.signal, headers: {...(body !== undefined ? {'Content-Type': 'application/json'} : {}),
      ...(token ? {Authorization: `Bearer ${token}`} : {}), ...headers}, ...(body !== undefined ? {body: JSON.stringify(body)} : {})})
    data = await response.json().catch(() => ({}))
  } catch {
    const error = new Error(controller.signal.aborted ? '请求超时，已保留当前填写内容。' : '网络连接失败，请检查网络后重试。')
    error.timeout = controller.signal.aborted
    error.network = !controller.signal.aborted
    throw error
  }
  finally { clearTimeout(timeout) }
  if (!response.ok) {
    const error = new Error(data.message || data.errors?.map(e => e.message).join('；') || `请求失败（HTTP ${response.status}）`)
    error.status = response.status; error.data = data; throw error
  }
  return data
}
