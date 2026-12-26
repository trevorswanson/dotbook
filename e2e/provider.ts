import { createHash, generateKeyPairSync, randomBytes, sign } from 'node:crypto'
import { createServer } from 'node:http'

/** Where the server reaches the provider, which may be from inside a container. The browser is always on this machine. */
const ISSUER = process.env.DOTBOOK_OIDC_ISSUER ?? ''
const PORT = Number(new URL(ISSUER || 'http://localhost:9420').port)
export const hasProvider = !!ISSUER

/** Plays a sign-in provider, where people sign in by saying who they are. */
export function startProvider() {
  const { publicKey, privateKey } = generateKeyPairSync('rsa', { modulusLength: 2048 })
  const codes = new Map<string, { who: string; nonce: string; challenge: string }>()
  const b64 = (v: object) => Buffer.from(JSON.stringify(v)).toString('base64url')
  const server = createServer(async (req, res) => {
    const url = new URL(req.url ?? '/', `http://localhost:${PORT}`)
    const json = (v: object, status = 200) =>
      res.writeHead(status, { 'Content-Type': 'application/json' }).end(JSON.stringify(v))
    const q = url.searchParams
    switch (url.pathname) {
      case '/.well-known/openid-configuration':
        return json({
          issuer: ISSUER,
          authorization_endpoint: `http://localhost:${PORT}/authorize`,
          token_endpoint: `${ISSUER}/token`,
          jwks_uri: `${ISSUER}/keys`,
          id_token_signing_alg_values_supported: ['RS256'],
        })
      case '/keys':
        return json({ keys: [{ ...publicKey.export({ format: 'jwk' }), kid: '1', alg: 'RS256', use: 'sig' }] })
      case '/authorize': {
        const to = (who: string) => {
          const back = new URL(q.get('redirect_uri') ?? '')
          back.searchParams.set('state', q.get('state') ?? '')
          if (who) {
            const code = randomBytes(16).toString('hex')
            codes.set(code, { who, nonce: q.get('nonce') ?? '', challenge: q.get('code_challenge') ?? '' })
            back.searchParams.set('code', code)
          } else back.searchParams.set('error', 'access_denied')
          return back.href.replaceAll('&', '&amp;')
        }
        return res
          .writeHead(200, { 'Content-Type': 'text/html' })
          .end(
            `<h1>Who are you?</h1>${['dana', 'robin.at.work', 'nobody'].map((w) => `<p><a href="${to(w)}">${w}</a>`).join('')}<p><a href="${to('')}">Cancel</a>`,
          )
      }
      case '/token': {
        let body = ''
        for await (const part of req) body += part
        const form = new URLSearchParams(body)
        const code = codes.get(form.get('code') ?? '')
        codes.delete(form.get('code') ?? '')
        const challenge = createHash('sha256')
          .update(form.get('code_verifier') ?? '')
          .digest('base64url')
        if (code?.challenge !== challenge) return json({ error: 'invalid_grant' }, 400)
        const now = Math.floor(Date.now() / 1000)
        const text = `${b64({ alg: 'RS256', kid: '1' })}.${b64({ iss: ISSUER, aud: 'dotbook', sub: `id of ${code.who}`, iat: now, exp: now + 60, nonce: code.nonce, preferred_username: code.who })}`
        const id_token = `${text}.${sign('sha256', Buffer.from(text), privateKey).toString('base64url')}`
        return json({ access_token: 'x', token_type: 'Bearer', id_token })
      }
    }
    res.writeHead(404).end()
  })
  return new Promise<() => void>((done) => server.listen(PORT, () => done(() => server.close())))
}
