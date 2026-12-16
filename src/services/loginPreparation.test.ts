import { afterEach, expect, it, vi } from 'vitest'
import { api, prepareLoginCsrf, resetCsrf } from './http'

const response = (data: object) => new Response(JSON.stringify({ data }))
const csrf = (token: string) => response({ headerName: 'X-CSRF', token })
const submit = () => api.post('/auth/login', { account: 'LOCAL', password: 'example' })

afterEach(() => { resetCsrf(); vi.unstubAllGlobals() })

it('prepares only a CSRF token and shares the pending GET with a login', async () => {
  let finish!: (response: Response) => void
  const fetcher = vi.fn().mockImplementationOnce(() => new Promise<Response>(resolve => { finish = resolve }))
    .mockResolvedValueOnce(response({ role: 'operations_employee' }))
  vi.stubGlobal('fetch', fetcher)
  prepareLoginCsrf()
  prepareLoginCsrf()
  const pending = submit()
  expect(fetcher).toHaveBeenCalledTimes(1)
  expect(fetcher.mock.calls[0]![0]).toBe('/api/v1/auth/csrf')
  expect(fetcher.mock.calls[0]![1].body).toBeUndefined()
  finish(csrf('prepared'))
  await expect(pending).resolves.toEqual({ role: 'operations_employee' })
  expect(fetcher).toHaveBeenCalledTimes(2)
  expect(fetcher.mock.calls[1]![1].headers.get('X-CSRF')).toBe('prepared')
})

it('recovers from failed preparation without replaying the login POST', async () => {
  const fetcher = vi.fn().mockRejectedValueOnce(new Error('offline')).mockResolvedValueOnce(csrf('fresh'))
    .mockResolvedValueOnce(new Response(JSON.stringify({ code: 'LOGIN_BUSY' }), { status: 503 }))
  vi.stubGlobal('fetch', fetcher)
  prepareLoginCsrf()
  await expect(submit()).rejects.toMatchObject({ code: 'LOGIN_BUSY', status: 503 })
  expect(fetcher.mock.calls.map(([path]) => path)).toEqual(['/api/v1/auth/csrf', '/api/v1/auth/csrf', '/api/v1/auth/login'])
})

it('never restores a late token from a previous session', async () => {
  let finish!: (response: Response) => void
  const fetcher = vi.fn().mockImplementationOnce(() => new Promise<Response>(resolve => { finish = resolve }))
    .mockResolvedValueOnce(csrf('current')).mockResolvedValueOnce(response({})).mockResolvedValueOnce(response({}))
  vi.stubGlobal('fetch', fetcher)
  prepareLoginCsrf()
  resetCsrf()
  await submit()
  finish(csrf('old'))
  await new Promise(resolve => setTimeout(resolve, 0))
  await api.post('/auth/logout')
  expect(fetcher.mock.calls[3]![1].headers.get('X-CSRF')).toBe('current')
})
