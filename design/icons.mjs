// Draws the PNG icons from web/public/icon.svg. Run from web/: node ../design/icons.mjs
import { createRequire } from 'node:module'
import { readFileSync, writeFileSync } from 'node:fs'
const { Resvg } = createRequire(process.cwd() + '/')('@resvg/resvg-js')
const svg = readFileSync('public/icon.svg', 'utf8')
for (const size of [192, 512])
  writeFileSync(`public/icon-${size}.png`, new Resvg(svg, { fitTo: { mode: 'width', value: size } }).render().asPng())
