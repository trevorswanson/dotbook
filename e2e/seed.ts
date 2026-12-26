// A made-up journal for a made-up person, on a fixed date.
export const NOW = new Date('2027-03-10T14:30:00Z') // a Wednesday
export const PASSWORD = process.env.DOTBOOK_PASSWORD ?? 'a long password'
const url = process.env.DOTBOOK_URL ?? 'http://localhost:8420'

const T = '2027-03-10'
let n = 0
type F = Record<string, unknown>
const rows: { id: string; type: string; f: F }[] = []
const at = (day: string) => Date.parse(day + 'T13:00:00Z') + ++n * 60000
const item = (kind: string, text: string, log: string, f: F = {}) => {
  const id = (f.id as string) ?? 'seed' + String(++n).padStart(4, '0')
  delete f.id
  const time = at(log.startsWith('d/') ? log.slice(2) : '2027-03-01')
  rows.push({ id, type: 'item', f: { kind, text, log, order: time, created: time, ...f } })
  return id
}
const mark = (id: string, log: string, to: string) =>
  rows.push({
    id: `mark:${id}:${log.replace('/', ':')}`,
    type: 'mark',
    f: { item: id, log, to, order: at(T), at: at(T) },
  })

export async function seed() {
  rows.length = 0
  rows.push(
    { id: 'kitchen', type: 'collection', f: { title: 'Kitchen remodel', order: 1 } },
    { id: 'books', type: 'collection', f: { title: 'Books to read', order: 2 } },
    { id: 'trip', type: 'collection', f: { title: 'Lake trip', order: 3 } },
  )
  // today
  item('task', 'Call the plumber about the sink', 'd/' + T, { star: true, id: 'plumber' })
  item('event', 'Standup', 'd/' + T, { date: T, time: '09:30', done: null })
  item('note', 'Sink cabinet is 60 cm wide, not 80', 'd/' + T)
  item('task', 'Renew the parking permit', 'd/' + T, { done: at(T) })
  item('note', 'Put the paint samples up by the window', 'd/' + T, { idea: true })
  item('task', 'Pay the water bill', 'd/' + T, { date: '2027-03-12', by: true })
  const later = item('event', 'School concert', 'f/2027-04', { date: '2027-04-22', time: '18:30' })
  mark(later, 'd/' + T, 'f/2027-04')
  // earlier days
  const boiler = item('task', 'Compare boiler quotes', 'd/2027-03-08')
  for (const d of ['2027-03-02', '2027-03-04', '2027-03-05']) mark(boiler, 'd/' + d, 'd/2027-03-08')
  item('task', 'Send Dana the agenda', 'd/2027-03-09')
  item('task', 'Book the campsite', 'd/2027-03-09')
  item('task', 'Return the library books', 'd/2027-03-09', { order: at('2027-03-09') + 1000 })
  item('event', 'Dinner at Lena and Jo', 'd/2027-03-06')
  item('note', 'Lena knows a good tiler', 'd/2027-03-06', { star: true })
  item('task', 'Order the cabinet doors', 'd/2027-03-03', { done: at('2027-03-03') })
  item('task', 'File the insurance claim', 'd/2027-03-05', { done: at('2027-03-05') })
  // month, future, collections
  item('task', 'Get the bikes serviced', 'm/2027-03')
  item('task', 'Finish the photo book', 'm/2027-03', { done: at(T) })
  item('task', 'Clear out the garage', 'm/2027-02')
  item('event', 'Car inspection', 'd/2027-03-18', { date: '2027-03-18', time: '08:00' })
  item('event', 'Grandma visits', 'd/2027-03-27', { date: '2027-03-27' })
  item('task', 'Sort the winter clothes', 'f/2027-03')
  item('task', 'Renew passports', 'f/2027-06')
  item('event', 'Lake trip', 'f/2027-07', { date: '2027-07-09' })
  item('task', 'Learn to bake sourdough', 'f/someday')
  item('task', 'Pick the countertop', 'c/kitchen', { date: '2027-03-16', by: true })
  const tiles = item('task', 'Order tiles', 'c/kitchen', { id: 'tiles0001' })
  item('note', 'Two boxes extra for cuts', 'c/kitchen', { parent: tiles })
  item('task', 'Measure the window wall', 'c/kitchen', { done: at('2027-03-04') })
  mark('plumber', 'c/kitchen', 'd/' + T)
  item('note', 'The Left Hand of Darkness', 'c/books')
  for (const [id, name, goal] of [
    ['h1', 'Read', 7],
    ['h2', 'Walk outside', 5],
    ['h3', 'No phone after ten', 5],
  ] as const) {
    rows.push({ id, type: 'habit', f: { name, goal, order: ++n } })
    for (let d = 1; d <= 10; d++)
      if ((d * (goal + n)) % 3)
        rows.push({
          id: `tick:${id}:2027-03-${String(d).padStart(2, '0')}`,
          type: 'tick',
          f: { habit: id, date: `2027-03-${String(d).padStart(2, '0')}`, on: true },
        })
  }
  const review = (id: string, day: string, ...a: string[]) =>
    rows.push({ id, type: 'review', f: { ...Object.fromEntries(a.map((t, n) => ['a' + (n + 1), t])), done: at(day) } })
  review('m:2026-12', '2027-01-02', 'Two weeks with everyone in one house', 'Saying yes to every invitation')
  review('w:2027-02-08', '2027-02-15', 'Swam twice')
  review('w:2027-02-22', '2027-03-01', 'The cabinets are ordered', 'Too many calls in the mornings', 'Pick the tiles')
  const post = async (path: string, body: unknown, token = '') => {
    const res = await fetch(url + path, {
      method: 'POST',
      headers: { 'Content-Type': 'application/json', Authorization: 'Bearer ' + token },
      body: JSON.stringify(body),
    })
    if (!res.ok) throw new Error(`${path}: ${res.status} ${await res.text()}`)
    return res.json()
  }
  const { token } = await post('/api/login', { password: PASSWORD, device: 'Seed' })
  const ts = (Date.now() - 3600_000).toString(36).padStart(9, '0') + '-000-seed'
  const changes = rows.map((r) => ({
    ...r,
    f: Object.fromEntries(Object.entries(r.f).map(([k, v]) => [k, { v, ts, base: '' }])),
  }))
  await post('/api/sync', { protocol: 1, epoch: '', cursor: 0, changes }, token)
}
