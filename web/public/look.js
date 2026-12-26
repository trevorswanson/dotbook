// How the app looks in this browser. Runs before the page is drawn, so that a dark page never starts with a white flash.
// The settings page changes it through src/look.ts.
window.applyLook = () => {
  let look = {}
  try { look = JSON.parse(localStorage.getItem('dotbook-look')) ?? {} } catch { /* storage is blocked or damaged */ }
  const root = document.documentElement
  for (const key of ['theme', 'size', 'paper', 'rows']) {
    if (look[key]) root.dataset[key] = look[key]
    else delete root.dataset[key]
  }
  // The color around the page, which the browser draws.
  for (const meta of document.querySelectorAll('meta[name=theme-color]')) {
    meta.dataset.of ??= meta.media.includes('dark') ? 'dark' : 'light'
    meta.media = look.theme ? (look.theme === meta.dataset.of ? 'all' : 'not all') : `(prefers-color-scheme: ${meta.dataset.of})`
  }
}
window.applyLook()
