#!/usr/bin/env node
// 決まり（AGENTS.md・docs/standards/android.md）の検査。CI の関門。破っていれば終了コード 1
import { createHash } from 'node:crypto'
import { execFileSync } from 'node:child_process'
import { existsSync, readFileSync } from 'node:fs'
import { dirname, join, relative, resolve } from 'node:path'
import { fileURLToPath } from 'node:url'

const root = resolve(dirname(fileURLToPath(import.meta.url)), '..')
const git = (...a) => execFileSync('git', a, { cwd: root, encoding: 'utf8', stdio: ['ignore', 'pipe', 'ignore'] })
const read = (p) => readFileSync(join(root, p), 'utf8').replace(/\r\n/g, '\n')
// まだ commit していない新しいファイルも見る
const files = git('-c', 'core.quotePath=false', 'ls-files', '-co', '--exclude-standard').split('\n').filter((p) => p && existsSync(join(root, p)))
const bad = []
const MAIN = 'android/app/src/main'
const SRC = `${MAIN}/java/app/pantops/vision`

// 1) 1ファイル500行まで
const MAX_LINES = 500
for (const p of files.filter((p) => /\.(kt|py|mjs)$/.test(p))) {
  const n = read(p).replace(/\n$/, '').split('\n').length
  if (n > MAX_LINES) bad.push(`${p}: ${n}行（上限 ${MAX_LINES}行。役目ごとに分ける）`)
}

// 2) 計算のファイルは Android を読まない（JVM のテストで確かめられるように保つ）
const PURE = ['Album', 'Catalog', 'Detection', 'Experiment', 'Flow', 'Items', 'Motion', 'Pace', 'Parts', 'Room', 'Scene', 'Sight', 'Sweep', 'Tracker', 'Upright']
for (const p of PURE.map((n) => `${SRC}/${n}.kt`)) {
  if (!files.includes(p)) bad.push(`${p} が無い（改名したら scripts/check.mjs の PURE も直す）`)
  else for (const m of read(p).matchAll(/^import ((?:android|androidx|com\.google)\..+)$/gm)) bad.push(`${p}: ${m[1]} を読んでいる（計算は Android から離す）`)
}

// 3) 公開リポジトリに入れない物
for (const p of files) {
  if (/\.(jks|keystore|p12|mp4|mov)$/i.test(p)) bad.push(`${p}: 鍵・映像は入れない`)
  if (!/\.(kt|kts|py|mjs|md|yml|xml|json|properties|toml|txt|csv)$/.test(p)) continue
  if (/sk-ant-[A-Za-z0-9_-]{20,}|AIza[A-Za-z0-9_-]{35}|gh[pousr]_[A-Za-z0-9]{36}|-----BEGIN [A-Z ]*PRIVATE KEY-----/.test(read(p))) bad.push(`${p}: 鍵らしい文字がある（本物なら、消すだけでなく鍵を無効にする）`)
}

// 4) テストを黙って外さない
for (const p of files.filter((p) => p.startsWith('android/app/src/test/') && p.endsWith('.kt'))) {
  read(p).split('\n').forEach((l, i) => { if (/@Ignore\b/.test(l) && !/VIS-\d+/.test(l)) bad.push(`${p}:${i + 1}: @Ignore に理由とタスクの ID が無い`) })
}

// 5) 文書: 先頭の summary・status、「最終更新:」、相対リンク、記録のファイル名
const SESSION = /^docs\/sessions\//
for (const p of files.filter((p) => p.endsWith('.md'))) {
  const text = read(p)
  if (p.startsWith('docs/') && !SESSION.test(p)) {
    const head = text.match(/^---\n([\s\S]*?)\n---\n/)?.[1] ?? ''
    if (!/^summary: *\S/m.test(head) || !/^status: *(現行|規範|記録)$/m.test(head)) bad.push(`${p}: 先頭に summary と status（現行・規範・記録）が要る`)
    if (/^最終更新[:：]/m.test(text)) bad.push(`${p}: 「最終更新:」は書かない（reviewed を使う）`)
  }
  if (SESSION.test(p) && !p.endsWith('/README.md') && !/\/\d{4}-\d\d-\d\d-\d{4}-[a-z0-9]+(-[a-z0-9]+)*\.md$/.test(p)) bad.push(`${p}: 名前は YYYY-MM-DD-HHMM-<slug>.md`)
  for (const m of text.replace(/```[\s\S]*?```/g, '').replace(/`[^`\n]*`/g, '').matchAll(/\]\(([^)\s]+)\)/g)) {
    const target = m[1].split('#')[0]
    if (!target || /^[a-z]+:/i.test(target)) continue
    if (!existsSync(resolve(root, dirname(p), decodeURI(target)))) bad.push(`${p}: リンク切れ ${m[1]}`)
  }
}

// 6) models/ の中身が、アプリの確かめる大きさ・ハッシュと合う（書き換えると、利用者の端末で取り込みに失敗する）
const specs = [...read(`${SRC}/Models.kt`).matchAll(/\/([\w.-]+\.tflite)",\s*([\d_]+),\s*"([0-9a-f]{64})"/g)]
for (const p of files.filter((p) => /^models\/.+\.tflite$/.test(p))) {
  const spec = specs.find((s) => s[1] === relative('models', p))
  if (!spec) continue // まだ使っていないモデル（先に置き、その commit をアプリに書く）
  const body = readFileSync(join(root, p))
  if (body.length !== Number(spec[2].replaceAll('_', '')) || createHash('sha256').update(body).digest('hex') !== spec[3]) bad.push(`${p}: Models.kt の大きさ・ハッシュと違う（書き換えず、別の名前で足す）`)
}
if (!specs.length) bad.push('Models.kt からモデルの一覧を読めない（scripts/check.mjs の読み方を直す）')

// 7) commit に AI の model の ID を書かない
if (/\bclaude-(opus|sonnet|haiku|fable)-\d/i.test(git('log', '-1', '--format=%B'))) bad.push('最後の commit の本文に model の ID がある')

// 8) 版の上げ忘れ: 配布済みの版と中身が違うのに版が同じだと、release.yml は何も配らずに成功する。
//    main では止め、ほかの branch では知らせるだけ（版は main へ入れるときに上げればよい）
const gradle = read('android/app/build.gradle.kts')
const name = gradle.match(/versionName = "([\d.]+)"/)?.[1]
const code = Number(gradle.match(/versionCode = (\d+)/)?.[1])
if (!name || !code) bad.push('build.gradle.kts から版を読めない')
const onMain = process.env.GITHUB_REF === 'refs/heads/main'
const report = (msg) => { if (onMain) bad.push(msg); else console.log(`${process.env.CI ? '::warning::' : '注意: '}${msg}`) }
const tags = git('tag', '-l', 'v*', '--sort=-v:refname').split('\n').filter(Boolean)
if (!tags.length) report('配布済みの版（tag）が見えないので、版の上げ忘れを確かめていない（git fetch --tags origin）')
else if (tags.includes(`v${name}`)) {
  if (git('diff', '--name-only', `v${name}`, '--', MAIN).trim()) report(`アプリの中身が配布済みの v${name} と違う。main へ入れるときに versionCode と versionName を上げる`)
} else {
  const last = Number(git('show', `${tags[0]}:android/app/build.gradle.kts`).match(/versionCode = (\d+)/)?.[1])
  if (code <= last) report(`versionCode ${code} が、配布済みの ${tags[0]}（${last}）より大きくない。端末で更新が出ない`)
}

if (bad.length) {
  console.error(`決まりの検査で NG（${bad.length}件）:\n${bad.map((b) => `  - ${b}`).join('\n')}`)
  process.exit(1)
}
console.log(`決まりの検査 OK（${files.length} files・v${name}）`)
