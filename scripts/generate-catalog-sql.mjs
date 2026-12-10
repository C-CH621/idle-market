// data/catalog.json is authoritative.
// V002__catalog.sql is an applied historical migration and MUST NOT be edited.
// Incremental catalog v2 changes are generated into db/migrations/V004__catalog_v2.sql
// using openGauss-compatible idempotent INSERT ... SELECT ... WHERE NOT EXISTS + UPDATE.
import { readFileSync, writeFileSync } from 'node:fs'
import { createHash } from 'node:crypto'
import { fileURLToPath } from 'node:url'

const root = new URL('../', import.meta.url)
const raw = readFileSync(new URL('data/catalog.json', root))
const catalog = JSON.parse(raw)
const quote = value => "'" + String(value).replaceAll("'", "''") + "'"
const lit = value => (typeof value === 'boolean' ? String(value) : quote(value))

const insertIfMissing = (table, columns, values, whereClause) =>
  `INSERT INTO trade.${table}(${columns.join(', ')}) SELECT ${values.map(lit).join(', ')} WHERE NOT EXISTS (SELECT 1 FROM trade.${table} WHERE ${whereClause});`
const updateRow = (table, assignments, whereClause) =>
  `UPDATE trade.${table} SET ${assignments.map(([col, val]) => `${col} = ${lit(val)}`).join(', ')} WHERE ${whereClause};`

const sha256 = createHash('sha256').update(raw).digest('hex')
const rows = [
  '-- Generated from data/catalog.json (incremental openGauss-compatible v2 migration).',
  '-- Preserves historical V002 rows and foreign keys; never edit applied V001-V003.',
  insertIfMissing('catalog_versions', ['version', 'source_sha256'], [catalog.version, sha256], `version = ${quote(catalog.version)}`),
  updateRow('catalog_versions', [['source_sha256', sha256]], `version = ${quote(catalog.version)}`)
]

const ids = new Set()
for (const category of catalog.categories) {
  if (ids.has(category.id)) throw new Error(`Duplicate ID ${category.id}`)
  ids.add(category.id)
  rows.push(insertIfMissing('categories', ['id', 'label', 'catalog_version'], [category.id, category.label, catalog.version], `id = ${quote(category.id)}`))
  rows.push(updateRow('categories', [['label', category.label], ['catalog_version', catalog.version]], `id = ${quote(category.id)}`))

  const skuIds = new Set()
  const configFields = category.fields.filter(f => f.kind === 'configuration')
  const configSigs = new Set()
  for (const sku of category.skus) {
    if (ids.has(sku.id)) throw new Error(`Duplicate ID ${sku.id}`)
    ids.add(sku.id)
    skuIds.add(sku.id)
    const sig = configFields.map(f => `${f.id}=${sku.configuration[f.id]}`).join('|')
    if (configSigs.has(sig)) throw new Error(`Duplicate SKU configuration ${sku.id}`)
    configSigs.add(sig)
    const configJson = JSON.stringify(sku.configuration)
    rows.push(insertIfMissing('skus', ['id', 'category_id', 'label', 'configuration_json', 'catalog_version'],
      [sku.id, category.id, sku.label, configJson, catalog.version], `id = ${quote(sku.id)}`))
    rows.push(updateRow('skus', [['category_id', category.id], ['label', sku.label], ['configuration_json', configJson], ['catalog_version', catalog.version]], `id = ${quote(sku.id)}`))
  }

  for (const field of category.fields) {
    if (ids.has(field.id)) throw new Error(`Duplicate ID ${field.id}`)
    ids.add(field.id)
    if (!field.appliesToSkuIds.every(id => skuIds.has(id))) throw new Error(`Invalid field SKU reference in ${field.id}`)
    rows.push(insertIfMissing('fields', ['id', 'category_id', 'label', 'selection', 'kind', 'required', 'catalog_version'],
      [field.id, category.id, field.label, field.selection, field.kind, field.required, catalog.version], `id = ${quote(field.id)}`))
    rows.push(updateRow('fields', [['category_id', category.id], ['label', field.label], ['selection', field.selection], ['kind', field.kind], ['required', field.required], ['catalog_version', catalog.version]], `id = ${quote(field.id)}`))
    for (const skuId of field.appliesToSkuIds) {
      rows.push(insertIfMissing('field_skus', ['field_id', 'sku_id'], [field.id, skuId], `field_id = ${quote(field.id)} AND sku_id = ${quote(skuId)}`))
    }
    for (const option of field.options) {
      if (ids.has(option.id)) throw new Error(`Duplicate ID ${option.id}`)
      ids.add(option.id)
      if (!option.appliesToSkuIds.length || !option.appliesToSkuIds.every(id => skuIds.has(id))) {
        throw new Error(`Invalid option SKU reference in ${option.id}`)
      }
      rows.push(insertIfMissing('options', ['id', 'field_id', 'label', 'catalog_version'],
        [option.id, field.id, option.label, catalog.version], `id = ${quote(option.id)}`))
      rows.push(updateRow('options', [['field_id', field.id], ['label', option.label], ['catalog_version', catalog.version]], `id = ${quote(option.id)}`))
      for (const skuId of option.appliesToSkuIds) {
        rows.push(insertIfMissing('option_skus', ['option_id', 'sku_id'], [option.id, skuId], `option_id = ${quote(option.id)} AND sku_id = ${quote(skuId)}`))
      }
    }
  }

  for (const group of category.exclusiveGroups) {
    if (ids.has(group.id)) throw new Error(`Duplicate ID ${group.id}`)
    ids.add(group.id)
    for (const other of group.otherOptionIds) {
      rows.push(insertIfMissing('option_exclusions', ['group_id', 'field_id', 'exclusive_option_id', 'conflicting_option_id'],
        [group.id, group.fieldId, group.exclusiveOptionId, other], `group_id = ${quote(group.id)} AND conflicting_option_id = ${quote(other)}`))
      rows.push(updateRow('option_exclusions', [['field_id', group.fieldId], ['exclusive_option_id', group.exclusiveOptionId]],
        `group_id = ${quote(group.id)} AND conflicting_option_id = ${quote(other)}`))
    }
  }
}

rows.push('')
const output = rows.join('\n')
const target = new URL('db/migrations/V004__catalog_v2.sql', root)
if (process.argv.includes('--check')) {
  if (readFileSync(target, 'utf8') !== output) {
    throw new Error('Catalog SQL V004 is stale. Regenerate db/migrations/V004__catalog_v2.sql or add a new migration if already applied.')
  }
  console.log(`Catalog and migration match: ${catalog.version}`)
} else {
  writeFileSync(target, output, 'utf8')
  console.log(`Generated ${fileURLToPath(target)}`)
}
