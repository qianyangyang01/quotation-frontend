// @vitest-environment happy-dom
import { afterEach, beforeEach, expect, it, vi } from 'vitest'
import { authState, initializeAuth, login } from '@/data/authStore'
import { clearLoginIncidents, describeIncident, loginIncidents, recordLoginFailure } from './loginDiagnostics'
import { prepareLoginCsrf, resetCsrf, setRequestAccount } from './http'

const response = (data: object) => new Response(JSON.stringify({ data }))
const token = () => response({ headerName: 'X-CSRF', token: 'dummy-private-token' })
const user = { id: 'p', account: 'LOCALBUY', role: 'purchase', name: 'private-name', permissions: ['purchase'], mustChangePassword: true }
const submit = () => login('localbuy', 'dummy-private-password')
const fetcher = vi.fn()
const calls = () => fetcher.mock.calls.map(([path]) => path.replace('/api/v1/auth/', ''))
beforeEach(() => {
  fetcher.mockReset()
  vi.stubGlobal('fetch', fetcher)
  authState.current = null
  authState.initialized = false
  authState.permissions = []
  setRequestAccount('')
  clearLoginIncidents()
})
afterEach(() => { resetCsrf(); vi.unstubAllGlobals(); vi.restoreAllMocks(); clearLoginIncidents() })

it('recovers a temporary preflight outage and submits only once', async () => {
  fetcher.mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValueOnce(token()).mockResolvedValueOnce(response(user))
  expect((await submit()).ok).toBe(true)
  expect(calls()).toEqual(['csrf','csrf','login'])
  expect(loginIncidents.value[0]).toMatchObject({ stage: 'prepare', reason: 'network' })
})
it('never sends passwords if both connection checks fail', async () => {
  fetcher.mockRejectedValue(new DOMException('timeout','TimeoutError'))
  expect(await submit()).toMatchObject({ok:false, failure:{stage:'prepare', reason:'timeout'}})
  expect(calls()).toEqual(['csrf','csrf'])
  expect(fetcher.mock.calls.every(([, init]) => !init.body)).toBe(true)
})
it.each([['<html>gateway</html>'], ['{"data":{}}']])('rejects unusable preparation %s', async body => {
  fetcher.mockResolvedValueOnce(new Response(body))
  expect(await prepareLoginCsrf(true)).toMatchObject({reason:'invalid'})
  expect(calls()).toEqual(['csrf'])
})
it('validates a matching live session once after losing the response and keeps the password-change gate', async () => {
  fetcher.mockResolvedValueOnce(token()).mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValueOnce(response(user))
  expect(await submit()).toMatchObject({ok:true,user:{role:'purchase',mustChangePassword:true}})
  expect(calls()).toEqual(['csrf','login','me'])
  expect(fetcher.mock.calls[2]![1]).toMatchObject({method:'GET', cache:'no-store'})
})
it('does not accept another account after a timed-out login', async () => {
  fetcher.mockResolvedValueOnce(token()).mockRejectedValueOnce(new DOMException('timeout','TimeoutError')).mockResolvedValueOnce(response({...user, account:'OTHER'}))
  expect((await submit()).ok).toBe(false)
  expect(authState.current).toBeNull()
  expect(calls()).toEqual(['csrf','login','me'])
})
it.each([401,403,429,503])('does not replay or verify rejected POST %i', async status => {
  fetcher.mockResolvedValueOnce(token()).mockResolvedValueOnce(new Response(JSON.stringify({code:'LOGIN_ERROR',message:'账号或密码错误'}),{status}))
  const result=await submit()
  expect(result.ok).toBe(false)
  expect(calls()).toEqual(['csrf','login'])
  expect(loginIncidents.value).toHaveLength(status===401 ? 0 : 1)
  if(status===401) expect(result).toMatchObject({message:'账号或密码错误'})
})
it('times out initial session checks without logging a normal signed out session', async () => {
  fetcher.mockRejectedValueOnce(new DOMException('timeout','TimeoutError')).mockResolvedValueOnce(new Response('{}',{status:401}))
  await initializeAuth(true)
  await initializeAuth(true)
  expect(loginIncidents.value).toHaveLength(1)
  expect(loginIncidents.value[0]).toMatchObject({stage:'session',reason:'timeout'})
})
it('only stores bounded anonymous diagnostic values', async () => {
  fetcher.mockResolvedValueOnce(token()).mockRejectedValueOnce(new TypeError(JSON.stringify(user))).mockRejectedValueOnce(new Error('dummy-private-password'))
  await submit()
  expect(loginIncidents.value.map(i=>i.stage)).toEqual(['verify','submit'])
  expect(localStorage.getItem('quotation.login.diagnostics.v1') + loginIncidents.value.map(describeIncident).join('')).not.toMatch(/LOCALBUY|dummy|private|password|token/i)
  for(let i=0;i<25;i++) recordLoginFailure('prepare',new Error('LOCALBUY'), Date.now())
  expect(loginIncidents.value).toHaveLength(20)
  clearLoginIncidents()
  expect(localStorage.getItem('quotation.login.diagnostics.v1')).toBeNull()
})
it('can still sign in with local storage disabled', async () => {
  vi.spyOn(Storage.prototype,'setItem').mockImplementation(()=>{ throw new Error('Disabled') })
  fetcher.mockRejectedValueOnce(new TypeError('Failed to fetch')).mockResolvedValueOnce(token()).mockResolvedValueOnce(response(user))
  expect((await submit()).ok).toBe(true)
})
