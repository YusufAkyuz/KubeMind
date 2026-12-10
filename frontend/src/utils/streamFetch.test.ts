import { afterEach, describe, expect, it, vi } from 'vitest'
import { StreamHttpError, streamText } from './streamFetch'

function respondWith(res: Response) {
  vi.stubGlobal('fetch', vi.fn().mockResolvedValue(res))
}

describe('streamText', () => {
  afterEach(() => vi.unstubAllGlobals())

  it('streams the body chunk by chunk', async () => {
    respondWith(new Response('kind: ConfigMap\n'))
    const chunks: string[] = []

    await streamText('/api/x', {}, (c) => chunks.push(c))

    expect(chunks.join('')).toBe('kind: ConfigMap\n')
  })

  it("reports a refusal in the server's own words", async () => {
    // The only way a user learns *why* their manifest never went to the model.
    respondWith(new Response(JSON.stringify({ error: "The YAML doesn't parse (line 4)" }), {
      status: 400,
      headers: { 'Content-Type': 'application/json' },
    }))

    const failure = await streamText('/api/x', {}, () => {}).catch((e: unknown) => e)

    expect(failure).toBeInstanceOf(StreamHttpError)
    expect((failure as StreamHttpError).status).toBe(400)
    expect((failure as StreamHttpError).message).toBe("The YAML doesn't parse (line 4)")
  })

  it('falls back to the status when the body is not the API error shape', async () => {
    respondWith(new Response('<html>Bad Gateway</html>', { status: 502 }))

    await expect(streamText('/api/x', {}, () => {})).rejects.toThrow('Request failed (502)')
  })

  it('keeps 403 as a plain authorization message', async () => {
    respondWith(new Response(JSON.stringify({ error: 'Invalid CSRF token' }), { status: 403 }))

    await expect(streamText('/api/x', {}, () => {})).rejects.toThrow('Not authorized')
  })
})
