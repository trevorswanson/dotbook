import { signal } from '@preact/signals'

/** What each browser keeps for itself. Nothing set means the usual look, which follows the device. */
export interface Look {
  theme?: 'light' | 'dark'
  size?: 'small' | 'large'
  paper?: 'plain'
  rows?: 'compact'
}
declare global {
  interface Window {
    applyLook?: () => void
  }
} // in public/look.js

const KEY = 'dotbook-look'
const read = (): Look => {
  try {
    return JSON.parse(localStorage.getItem(KEY)!) ?? {}
  } catch {
    return {}
  }
}

export const look = signal<Look>(read())
const show = () => {
  look.value = read()
  window.applyLook?.()
}

export function setLook(change: Look) {
  localStorage.setItem(KEY, JSON.stringify({ ...look.value, ...change }))
  show()
}
addEventListener('storage', (e) => {
  if (e.key === KEY) show()
}) // changed in another tab
