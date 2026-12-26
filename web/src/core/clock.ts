// Hybrid logical clock. A stamp is '<9 base-36 digits of ms>-<3 of counter>-<device>', and sorts in time order.
const pad = (n: number, w: number) => n.toString(36).padStart(w, '0')
export const makeStamp = (ms: number, counter: number, node: string) => `${pad(ms, 9)}-${pad(counter, 3)}-${node}`
export const stampMs = (ts: string) => parseInt(ts.slice(0, 9), 36)
export const stampNode = (ts: string) => ts.slice(14)
const COUNTER_END = 36 ** 3

export class Clock {
  private ms = 0
  private counter = 0
  /** Server time minus device time. */
  offset = 0
  constructor(
    public node: string,
    private wall: () => number = Date.now,
  ) {}

  next(): string {
    const now = this.wall() + this.offset
    if (now > this.ms) [this.ms, this.counter] = [now, 0]
    else if (++this.counter >= COUNTER_END) [this.ms, this.counter] = [this.ms + 1, 0]
    return makeStamp(this.ms, this.counter, this.node)
  }
  /** Never hand out a stamp older than one already seen. */
  saw(ts: string) {
    const ms = stampMs(ts)
    if (ms > this.ms) [this.ms, this.counter] = [ms, parseInt(ts.slice(10, 13), 36)]
    else if (ms === this.ms) this.counter = Math.max(this.counter, parseInt(ts.slice(10, 13), 36))
  }
  /** Start over from the server's time, after it refused a stamp from the future. */
  reset(serverNow: number) {
    this.offset = serverNow - this.wall()
    this.ms = serverNow - 1
    this.counter = 0
  }
}

const ALPHABET = '0123456789abcdefghijklmnopqrstuvwxyz'
export function randomId(length = 14): string {
  // Not randomUUID: browsers only offer that over https.
  let id = ''
  // 252 is the last multiple of 36 in a byte. Counting the four above it would make 0 to 3 come up more often.
  while (id.length < length)
    for (const b of crypto.getRandomValues(new Uint8Array(length - id.length))) if (b < 252) id += ALPHABET[b % 36]
  return id
}
