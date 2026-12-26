import { ClockRefused, Refused, SignInNeeded, type Link, type SyncReply } from './sync'
import type { Pending } from './store'

export class Http implements Link {
  /** The browser signs in with a cookie. Tests, which have none, pass a token. */
  constructor(
    private base = '',
    private token = '',
  ) {}

  async call<T>(method: string, path: string, body?: unknown, signal?: AbortSignal): Promise<T> {
    const res = await fetch(this.base + path, {
      method,
      signal,
      redirect: 'error',
      cache: 'no-store',
      headers: {
        'X-Dotbook': '1',
        ...(body !== undefined && { 'Content-Type': 'application/json' }),
        ...(this.token && { Authorization: 'Bearer ' + this.token }),
      },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
    const out = await res.json()
    if (res.ok) return out
    if (res.status === 401) throw new SignInNeeded(out.error)
    if (res.status === 409 && out.error === 'clock') throw new ClockRefused(out.now)
    if (res.status === 422 || res.status === 413) throw new Refused(out.error)
    throw new Error(out.error ?? String(res.status))
  }
  sync(body: { protocol: number; epoch: string; cursor: number; changes: Pending[] }, signal: AbortSignal) {
    return this.call<SyncReply>('POST', '/api/sync', body, signal)
  }
  async wait(cursor: number, signal: AbortSignal) {
    return (await this.call<{ cursor: number }>('GET', '/api/wait?cursor=' + cursor, undefined, signal)).cursor
  }
}
