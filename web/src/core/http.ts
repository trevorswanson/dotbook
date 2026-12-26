import type { Meta } from './store'
import { ClockRefused, type Link, Refused, SignInNeeded, type SyncReply } from './sync'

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
  sync(body: Parameters<Link['sync']>[0], signal: AbortSignal) {
    return this.call<SyncReply>('POST', '/api/sync', body, signal)
  }
  /** The way to a new journal that will take the place of this one. */
  filling(journal: string): Link {
    return {
      sync: (body, signal) => this.call<SyncReply>('POST', `/api/move/${journal}/sync`, body, signal),
      wait: () => Promise.reject(new Error('nobody else writes there')),
    }
  }
  async wait({ cursor, epoch }: Meta, signal: AbortSignal) {
    return (await this.call<{ cursor: number }>('GET', `/api/wait?cursor=${cursor}&epoch=${epoch}`, undefined, signal))
      .cursor
  }
}
