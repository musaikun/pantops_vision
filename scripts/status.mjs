#!/usr/bin/env node
// 今の状況を1枚で出す。作業の始めに読む
//   node scripts/status.mjs          … タスク・直近の作業・文書
//   node scripts/status.mjs --check  … 文書の鮮度だけを見て、古い候補があれば終了コード 1（CI の警告用）
import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync, readdirSync } from 'node:fs'
import { dirname, join, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const git = (...a) => execFileSync('git', a, { cwd: root, encoding: 'utf8' }).trim()
const read = (p) => readFileSync(join(root, p), 'utf8').replace(/\r\n/g, '\n')

const docs = readdirSync(join(root, 'docs'), { recursive: true }).map((n) => `docs/${n.replaceAll('\\', '/')}`)
  .filter((p) => p.endsWith('.md') && !p.startsWith('docs/sessions/')).sort()
const stale = []
const rows = docs.map((p) => {
  const head = read(p).match(/^---\n([\s\S]*?)\n---\n/)?.[1] ?? ''
  const get = (k) => head.match(new RegExp(`^${k}: *(.+)$`, 'm'))?.[1] ?? ''
  const covers = [...(head.match(/^covers:\n((?: +- .+\n?)+)/m)?.[1] ?? '').matchAll(/- (.+)/g)].map((m) => m[1].trim())
  const reviewed = get('reviewed')
  if (get('status') === '現行' && !reviewed) stale.push(`${p}: コードと突き合わせた日（reviewed）が無い`)
  for (const c of covers) {
    if (!existsSync(join(root, c))) { stale.push(`${p}: covers の ${c} が無い`); continue }
    const changed = git('log', '-1', '--format=%cs', '--', c)
    if (reviewed && changed > reviewed) stale.push(`${p}: ${c} が ${changed} に変わった（確認は ${reviewed}）`)
  }
  return `- ${p}（${get('status')}）— ${get('summary')}`
})

if (process.argv.includes('--check')) {
  for (const s of stale) console.log(`::warning::${s}`)
  if (!stale.length) console.log('文書の鮮度 OK')
  process.exit(stale.length ? 1 : 0)
}

const version = read('android/app/build.gradle.kts').match(/versionName = "(.+)"/)?.[1]
const tasks = read('docs/task-list.md').split('\n').filter((l) => /^\| VIS-\d+/.test(l)).map((l) => {
  const [, id, p, state, owner, note] = l.split('|').map((s) => s.trim())
  return `- ${id} ${p}・${state}・${owner} — ${note}`
})
const sessions = readdirSync(join(root, 'docs/sessions')).filter((n) => n !== 'README.md').sort().slice(-5).reverse().map((n) => {
  const t = read(`docs/sessions/${n}`)
  const rest = t.match(/^- 残件: *(.+)$/m)?.[1]
  return `- ${n.slice(0, 15)} ${t.match(/^# (?:[\d-]+ — )?(.+)$/m)?.[1] ?? n}${rest ? `\n  - 残件: ${rest}` : ''}`
})
const section = (title, list) => `## ${title}\n\n${list.length ? list.join('\n') : 'なし'}\n`
console.log([`# 状況 — v${version}（${git('log', '-1', '--format=%h %cs')}）\n`,
  section('タスク', tasks), section('直近の作業', sessions), section('古い候補', stale.map((s) => `- ${s}`)), section('文書', rows)].join('\n'))
