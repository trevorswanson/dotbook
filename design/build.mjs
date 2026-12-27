// Turns tokens.json into web/src/tokens.css, web/src/glyphs.ts and the Android Tokens.kt.
// Run: node design/build.mjs          Check that nothing is stale: node design/build.mjs --check
import { readFileSync, writeFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const root = fileURLToPath(new URL('..', import.meta.url))
const t = JSON.parse(readFileSync(root + 'design/tokens.json', 'utf8'))
const note = 'Made by design/build.mjs from design/tokens.json. Change it there.'
const { about: _, ...glyphs } = t.glyph
const { about: iconUse, ...icons } = t.icon
const dash = (s) => s.replace(/[A-Z]/g, (m) => '-' + m.toLowerCase())
const vars = (mode) =>
  Object.entries(t.color)
    .map(([k, v]) => `  --${dash(k)}: ${v[mode]};`)
    .join('\n')

const css = `/* ${note} */
:root {
  color-scheme: light dark;
${vars('light')}
${Object.entries(t.space)
  .map(([k, v]) => `  --space-${k}: ${v}px;`)
  .join('\n')}
${Object.entries(t.radius)
  .map(([k, v]) => `  --radius-${k}: ${v}px;`)
  .join('\n')}
  --grid: ${t.grid.size / 16}rem;
  --size-row: calc(${t.grid.control} * var(--grid));
  --size-column: calc(${t.grid.column} * var(--grid));
${Object.entries(t.motion)
  .map(([k, v]) => `  --motion-${k}: ${v}ms;`)
  .join('\n')}
${Object.entries(t.type)
  .map(
    ([k, v]) =>
      `  --type-${k}: ${v.weight} ${v.size / 16}rem/${v.rows === 1 ? 'var(--grid)' : `calc(${v.rows} * var(--grid))`} var(--font);`,
  )
  .join('\n')}
  --font: 'Atkinson Hyperlegible Next Variable', system-ui, sans-serif;
}
/* Whole pixels, so that lines and dots don't drift apart down a long page. */
@supports (width: round(1px, 1px)) {
  :root { --grid: round(${t.grid.size / 16}rem, 1px); }
}
@media (prefers-color-scheme: dark) {
  :root:not([data-theme='light']) {
${vars('dark').replace(/^/gm, '  ')}
  }
}
:root[data-theme='light'] { color-scheme: light; }
:root[data-theme='dark'] {
  color-scheme: dark;
${vars('dark')}
}
`
const ts = `// ${note}
export const glyphs = ${JSON.stringify(glyphs, null, 2)} as const
export type GlyphName = keyof typeof glyphs
/** ${iconUse} */
export const icons = ${JSON.stringify(icons, null, 2)} as const
export type IconName = keyof typeof icons
export const pageColor = { light: '${t.color.page.light}', dark: '${t.color.page.dark}' }
`
const argb = (hex) => '0xFF' + hex.slice(1)
const palette = (mode) =>
  Object.entries(t.color)
    .map(([k, v]) => `    ${k} = Color(${argb(v[mode])}),`)
    .join('\n')
const kt = `// ${note}
package dotbook.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

class Palette(
${Object.entries(t.color)
  .map(([k, v]) => `    /** ${v.use} */\n    val ${k}: Color,`)
  .join('\n')}
)

val LightPalette = Palette(
${palette('light')}
)

val DarkPalette = Palette(
${palette('dark')}
)

object Space {
${Object.entries(t.space)
  .map(([k, v]) => `    val ${k} = ${v}.dp`)
  .join('\n')}
}

object Radius {
${Object.entries(t.radius)
  .map(([k, v]) => `    val ${k} = ${v}.dp`)
  .join('\n')}
}

/** ${t.grid.about} */
object GridTokens {
    const val size = ${t.grid.size}
    const val control = ${t.grid.control}
    const val column = ${t.grid.column}
}

const val DRAW_MS = ${t.motion.draw}

/** [rows]: how many rows of the grid a line of it takes. */
class TypeToken(val size: Int, val rows: Int, val weight: Int)

object TypeTokens {
${Object.entries(t.type)
  .map(([k, v]) => `    val ${k} = TypeToken(${v.size}, ${v.rows}, ${v.weight})`)
  .join('\n')}
}

enum class Glyph(val path: String, val filled: Boolean) {
${Object.entries(glyphs)
  .map(([k, v]) => `    ${k}("${v.fill ?? v.stroke}", ${!!v.fill}),`)
  .join('\n')}
}

/** ${iconUse} */
object Icons {
${Object.entries(icons)
  .map(([k, v]) => `    const val ${k} = "${v}"`)
  .join('\n')}
}
`
const icon = (bg, fg, dot) =>
  `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 108 108"><rect width="108" height="108" fill="${bg}"/>${[30, 46, 62, 78].flatMap((x) => [30, 46, 62, 78].map((y) => (x === 46 && y === 46 ? '' : `<circle cx="${x}" cy="${y}" r="2.4" fill="${dot}"/>`))).join('')}<circle cx="46" cy="46" r="11" fill="${fg}"/></svg>\n`
const pen = t.color.pen.light
const files = {
  'web/src/tokens.css': css,
  'web/src/glyphs.ts': ts,
  'web/public/icon.svg': icon(pen, '#FFFFFF', '#8FA1EA'),
  'android/app/src/main/kotlin/dotbook/ui/Tokens.kt': kt,
}
// For the widgets, which can't draw paths themselves.
const drawings = {
  glyph_task: [glyphs.task, 'ink'],
  glyph_event: [glyphs.event, 'ink'],
  glyph_note: [glyphs.note, 'ink'],
  glyph_done: [glyphs.done, 'ink2'],
  glyph_star: [glyphs.star, 'red'],
  glyph_idea: [glyphs.idea, 'pen_ink'],
  ic_add: [{ stroke: icons.add }, 'pen_ink'],
}
const drawing = (size, paths) => `<?xml version="1.0" encoding="utf-8"?>
<!-- ${note} -->
<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="${size}dp" android:height="${size}dp" android:viewportWidth="24" android:viewportHeight="24">
${paths.join('\n')}
</vector>
`
const path = (shape, ink, width = 2) => {
  const paint = shape.fill
    ? `android:fillColor="@color/${ink}"`
    : `android:strokeWidth="${width}" android:strokeColor="@color/${ink}" android:strokeLineCap="round" android:strokeLineJoin="round"`
  return `    <path ${paint} android:pathData="${shape.fill ?? shape.stroke}" />`
}
const drawable = (name) => `android/app/src/main/res/drawable/${name}.xml`
for (const [name, [shape, ink]] of Object.entries(drawings)) files[drawable(name)] = drawing(24, [path(shape, ink)])
// A habit's box. A widget can only make a drawing smaller, so it is as large as the largest text needs.
const box = {
  stroke:
    'M6 2.5h12a3.5 3.5 0 0 1 3.5 3.5v12a3.5 3.5 0 0 1-3.5 3.5h-12a3.5 3.5 0 0 1-3.5-3.5v-12a3.5 3.5 0 0 1 3.5-3.5z',
}
files[drawable('box')] = drawing(96, [path(box, 'ink2', 1)])
files[drawable('box_done')] = drawing(96, [path(box, 'pen_ink', 1), path(glyphs.done, 'pen_ink')])
let stale = 0
for (const [name, body] of Object.entries(files)) {
  let old = ''
  try {
    old = readFileSync(root + name, 'utf8')
  } catch {}
  if (old === body) continue
  if (process.argv.includes('--check')) {
    console.error('stale: ' + name)
    stale = 1
  } else {
    writeFileSync(root + name, body)
    console.log('wrote ' + name)
  }
}
process.exit(stale)
