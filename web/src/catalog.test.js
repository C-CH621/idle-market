import { test } from 'node:test'
import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import { reactive } from 'vue'
import { changeSelection, makePayload, validateLocal, availableOptions } from './catalog.js'
const source = JSON.parse(readFileSync(new URL('../../data/catalog.json', import.meta.url)))
const catalogs = Object.fromEntries(source.categories.map(c => [c.id, {...c, version: source.version, category: c.id}]))
function filled(catalog, skuId = catalog.skus[0].id) {
  const sku = catalog.skus.find(s => s.id === skuId)
  return Object.fromEntries(catalog.fields.map(f => [f.id, [sku.configuration[f.id] || f.options[0].id]]))
}
for (const category of ['phone', 'laptop', 'pad']) {
  test(`${category}: every supported SKU passes with all required fields`, () => {
    const catalog = catalogs[category]
    for (const sku of catalog.skus) assert.deepEqual(validateLocal(catalog, makePayload(catalog, filled(catalog, sku.id))), [])
  })
  test(`${category}: selecting none and then a concrete item removes the conflict`, () => {
    const catalog = catalogs[category]
    for (const group of catalog.exclusiveGroups) {
      const field = catalog.fields.find(f => f.id === group.fieldId)
      let state = changeSelection(catalog, filled(catalog), field, group.otherOptionIds[0])
      assert.deepEqual(state[field.id], [group.otherOptionIds[0]])
      state = changeSelection(catalog, state, field, group.exclusiveOptionId)
      assert.deepEqual(state[field.id], [group.exclusiveOptionId])
    }
  })
}
test('changing laptop RAM clears unsupported old disk but retains actual condition', () => {
  const catalog = catalogs.laptop
  const state = changeSelection(catalog, filled(catalog), catalog.fields.find(f => f.id === 'laptop.ram'), 'laptop.ram.24')
  assert.deepEqual(state['laptop.disk'], [])
  assert.deepEqual(state['laptop.condition'], ['laptop.condition.like_new'])
  assert.deepEqual(availableOptions(catalog, state, catalog.fields.find(f => f.id === 'laptop.disk')).map(o => o.id), ['laptop.disk.1024'])
})
test('changing brand clears the incompatible model, CPU and GPU', () => {
  const catalog = catalogs.laptop
  const state = changeSelection(catalog, filled(catalog), catalog.fields[0], 'laptop.brand.lenovo')
  assert.deepEqual(state['laptop.model'], [])
  assert.deepEqual(state['laptop.cpu'], [])
  assert.deepEqual(state['laptop.gpu'], [])
})
test('changing pad RAM clears incompatible storage and network while retaining condition', () => {
  const catalog = catalogs.pad
  const state = changeSelection(catalog, filled(catalog), catalog.fields.find(f => f.id === 'pad.ram'), 'pad.ram.16')
  assert.deepEqual(state['pad.storage'], [])
  assert.deepEqual(state['pad.network'], [])
  assert.deepEqual(state['pad.condition'], ['pad.condition.like_new'])
  assert.deepEqual(availableOptions(catalog, state, catalog.fields.find(f => f.id === 'pad.storage')).map(o => o.id), ['pad.storage.1024'])
  assert.deepEqual(availableOptions(catalog, state, catalog.fields.find(f => f.id === 'pad.network')).map(o => o.id), ['pad.network.cellular'])
})
test('Vue reactive state can be changed and encoded without DataCloneError', () => {
  const catalog = catalogs.phone
  const state = reactive(filled(catalog))
  assert.doesNotThrow(() => changeSelection(catalog, state, catalog.fields[1], 'phone.model.iphone17'))
  assert.deepEqual(validateLocal(catalog, makePayload(catalog, state)), [])
})
test('cross category fields and options are rejected locally', () => {
  const catalog = catalogs.phone
  const payload = makePayload(catalog, filled(catalog))
  payload.selections['laptop.cpu'] = ['laptop.cpu.m5']
  payload.selections['phone.storage'] = ['laptop.disk.512']
  const errors = validateLocal(catalog, payload)
  assert.ok(errors.some(e => e.code === 'UNKNOWN_FIELD'))
  assert.ok(errors.some(e => e.code === 'INVALID_OPTION' && e.allowedValues.length))

  const padCatalog = catalogs.pad
  const padPayload = makePayload(padCatalog, filled(padCatalog))
  padPayload.selections['phone.ram'] = ['phone.ram.8']
  padPayload.selections['pad.storage'] = ['phone.storage.256']
  const padErrors = validateLocal(padCatalog, padPayload)
  assert.ok(padErrors.some(e => e.code === 'UNKNOWN_FIELD'))
  assert.ok(padErrors.some(e => e.code === 'INVALID_OPTION' && e.allowedValues.length))
})
