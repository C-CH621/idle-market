// Pure form operations. All IDs, choices and constraints come from the server dictionary.
export function compatibleSkus(catalog, selections, fields = catalog.fields.filter(f => f.kind === 'configuration')) {
  return catalog.skus.filter(sku => fields.every(f => !(selections[f.id]?.length) || selections[f.id].includes(sku.configuration[f.id])))
}
export function availableOptions(catalog, selections, field) {
  const index = catalog.fields.indexOf(field)
  const prior = catalog.fields.slice(0, index).filter(f => f.kind === 'configuration')
  const ids = compatibleSkus(catalog, selections, prior).map(s => s.id)
  return field.options.filter(o => o.appliesToSkuIds.some(id => ids.includes(id)))
}
export function resolveSku(catalog, selections) {
  if (catalog.fields.some(f => f.kind === 'configuration' && selections[f.id]?.length !== 1)) return null
  const matches = compatibleSkus(catalog, selections)
  return matches.length === 1 ? matches[0] : null
}
export function changeSelection(catalog, original, field, optionId, checked = true) {
  const selections = Object.fromEntries(Object.entries(original).map(([key, value]) => [key, [...value]]))
  if (field.selection === 'single') selections[field.id] = optionId ? [optionId] : []
  else {
    const chosen = new Set(selections[field.id] || [])
    checked ? chosen.add(optionId) : chosen.delete(optionId)
    for (const group of catalog.exclusiveGroups.filter(g => g.fieldId === field.id)) {
      if (checked && optionId === group.exclusiveOptionId) group.otherOptionIds.forEach(id => chosen.delete(id))
      else if (checked && group.otherOptionIds.includes(optionId)) chosen.delete(group.exclusiveOptionId)
    }
    selections[field.id] = [...chosen]
  }
  // Later configuration choices are retained only while they remain legal for earlier choices.
  const index = catalog.fields.indexOf(field)
  for (const next of catalog.fields.slice(index + 1)) {
    const allowed = availableOptions(catalog, selections, next).map(o => o.id)
    if (selections[next.id]) selections[next.id] = selections[next.id].filter(id => allowed.includes(id))
  }
  return selections
}
export function makePayload(catalog, selections) {
  return {category: catalog.category, catalogVersion: catalog.version, skuId: resolveSku(catalog, selections)?.id || null, selections: Object.fromEntries(Object.entries(selections).map(([key, value]) => [key, [...value]]))}
}
export function validateLocal(catalog, payload) {
  const errors = []
  const error = (field, code, message, allowedValues = []) => errors.push({field, code, message, allowedValues})
  const selections = payload.selections || {}
  if (payload.category !== catalog.category) error('category', 'INVALID_CATEGORY', '品类已变化，请重新选择')
  if (payload.catalogVersion !== catalog.version) error('catalogVersion', 'VERSION_MISMATCH', '请重新加载字典')
  const sku = catalog.skus.find(s => s.id === payload.skuId)
  if (!sku) error('skuId', 'INVALID_SKU', '请补齐品牌、型号及配置', catalog.skus.map(({id, label}) => ({id, label})))
  for (const id of Object.keys(selections)) if (!catalog.fields.some(f => f.id === id)) error(id, 'UNKNOWN_FIELD', '该字段不属于当前品类')
  for (const field of catalog.fields) {
    const selected = selections[field.id] || []
    const allowedValues = (sku ? field.options.filter(o => o.appliesToSkuIds.includes(sku.id)) : availableOptions(catalog, selections, field)).map(({id, label}) => ({id, label}))
    if (!Array.isArray(selected)) { error(field.id, 'INVALID_TYPE', '选项必须为数组', allowedValues); continue }
    if (field.required && !selected.length) error(field.id, 'REQUIRED', `请补选${field.label}`, allowedValues)
    if (field.selection === 'single' && selected.length > 1) error(field.id, 'SINGLE_SELECT', '只能选择一项', allowedValues)
    if (new Set(selected).size !== selected.length) error(field.id, 'DUPLICATE_OPTION', '选项不能重复', allowedValues)
    for (const id of selected) {
      const option = field.options.find(o => o.id === id)
      if (!option) error(field.id, 'INVALID_OPTION', '包含无效或跨品类选项', allowedValues)
      else if (sku && !option.appliesToSkuIds.includes(sku.id)) error(field.id, 'INCOMPATIBLE_OPTION', '选项不适用于当前 SKU', allowedValues)
    }
    for (const group of catalog.exclusiveGroups.filter(g => g.fieldId === field.id)) {
      if (selected.includes(group.exclusiveOptionId) && group.otherOptionIds.some(id => selected.includes(id))) error(field.id, 'EXCLUSIVE_OPTIONS', '互斥选项不能同时选择', allowedValues)
    }
  }
  if (!compatibleSkus(catalog, selections).length) error('skuId', 'INCOMPATIBLE_CONFIGURATION', '配置没有组成合法 SKU', catalog.skus.map(({id, label}) => ({id, label})))
  return errors
}
