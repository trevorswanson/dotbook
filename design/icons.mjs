// Draws the PNG icons from web/public/icon.svg. Run from web/: node ../design/icons.mjs

import { readFileSync, writeFileSync } from 'node:fs'
import { createRequire } from 'node:module'

const { Resvg } = createRequire(process.cwd() + '/')('@resvg/resvg-js')
const svg = readFileSync('public/icon.svg', 'utf8')
for (const size of [192, 512])
  writeFileSync(`public/icon-${size}.png`, new Resvg(svg, { fitTo: { mode: 'width', value: size } }).render().asPng())
