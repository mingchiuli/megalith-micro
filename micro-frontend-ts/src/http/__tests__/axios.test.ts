import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import axios, {
  AxiosError,
  AxiosHeaders,
  type AxiosAdapter,
  type AxiosRequestConfig,
  type AxiosResponse,
  type InternalAxiosRequestConfig
} from 'axios'
import { createHttpClients } from '@/http/axios'

const response = (
  config: AxiosRequestConfig,
  data: unknown = { data: null },
  headers: Record<string, string | string[]> = {}
): AxiosResponse => ({
  data,
  status: 200,
  statusText: 'OK',
  headers,
  config: config as InternalAxiosRequestConfig,
  request: {}
})

const unauthorized = (config: AxiosRequestConfig) => {
  const result = {
    ...response(
      config,
      { msg: 'unauthorized' },
      { 'www-authenticate': 'Bearer error="invalid_token"' }
    ),
    status: 401,
    statusText: 'Unauthorized'
  }
  return new AxiosError(
    'Unauthorized',
    AxiosError.ERR_BAD_REQUEST,
    config as InternalAxiosRequestConfig,
    undefined,
    result
  )
}

const forbidden = (config: AxiosRequestConfig) => {
  const result = {
    ...response(config, { msg: 'forbidden' }),
    status: 403,
    statusText: 'Forbidden'
  }
  return new AxiosError(
    'Forbidden',
    AxiosError.ERR_BAD_REQUEST,
    config as InternalAxiosRequestConfig,
    undefined,
    result
  )
}

describe('createHttpClients SSR context', () => {
  const originalAdapter = axios.defaults.adapter

  beforeEach(() => {
    vi.stubGlobal('window', undefined)
  })

  afterEach(() => {
    axios.defaults.adapter = originalAdapter
    vi.unstubAllGlobals()
    vi.restoreAllMocks()
  })

  it('forwards only the current request cookie and origin', async () => {
    const requests: InternalAxiosRequestConfig[] = []
    axios.defaults.adapter = vi.fn(async (config) => {
      requests.push(config)
      return response(config)
    }) as AxiosAdapter

    const first = createHttpClients({
      baseURL: 'http://gateway',
      cookie: 'megalith_access_token=first',
      origin: 'https://first.example'
    })
    const second = createHttpClients({
      baseURL: 'http://gateway',
      cookie: 'megalith_access_token=second',
      origin: 'https://second.example'
    })

    await Promise.all([first.httpClient.get('/one'), second.httpClient.get('/two')])

    const firstHeaders = AxiosHeaders.from(requests[0]!.headers)
    const secondHeaders = AxiosHeaders.from(requests[1]!.headers)
    expect(firstHeaders.get('Cookie')).toBe('megalith_access_token=first')
    expect(firstHeaders.get('Origin')).toBe('https://first.example')
    expect(secondHeaders.get('Cookie')).toBe('megalith_access_token=second')
    expect(secondHeaders.get('Origin')).toBe('https://second.example')
    expect(firstHeaders.has('traceparent')).toBe(false)
  })

  it('never refreshes or resubmits a rejected login', async () => {
    const adapter = vi.fn(async (config: InternalAxiosRequestConfig) => {
      throw unauthorized(config)
    })
    axios.defaults.adapter = adapter
    const { httpClient } = createHttpClients({})
    await expect(httpClient.post('/login', {})).rejects.toMatchObject({ response: { status: 401 } })
    expect(adapter).toHaveBeenCalledTimes(1)
  })

  it.each([
    ['/public/blog/info/7', 10],
    ['/public/blog/secret/7', 8]
  ] as const)('never retries a business rejection from %s', async (url, code) => {
    const adapter = vi.fn(async (config: InternalAxiosRequestConfig) => {
      const denied = { ...response(config, { code, msg: 'denied' }), status: 401 }
      throw new AxiosError('Unauthorized', AxiosError.ERR_BAD_REQUEST, config, undefined, denied)
    })
    axios.defaults.adapter = adapter
    const onUnauthorized = vi.fn()
    const { httpClient } = createHttpClients({ onUnauthorized })
    await expect(
      httpClient.request({ url, method: code === 8 ? 'POST' : 'GET' })
    ).rejects.toMatchObject({ response: { status: 401 } })
    expect(adapter).toHaveBeenCalledOnce()
    expect(onUnauthorized).not.toHaveBeenCalled()
  })

  it('refreshes once, retries with the new cookie, and exposes Set-Cookie', async () => {
    const setCookies = vi.fn()
    let protectedCalls = 0
    let refreshCalls = 0

    axios.defaults.adapter = vi.fn(async (config) => {
      if (config.url === '/token/refresh') {
        refreshCalls++
        return response(
          config,
          { data: null },
          {
            'set-cookie': ['megalith_access_token=new-token; Path=/; HttpOnly']
          }
        )
      }
      if (config.url === '/protected') {
        protectedCalls++
        if (protectedCalls <= 2) throw unauthorized(config)
        expect(AxiosHeaders.from(config.headers).get('Cookie')).toContain(
          'megalith_access_token=new-token'
        )
        return response(config, { data: { ok: true } })
      }
      throw new Error(`Unexpected URL: ${config.url}`)
    }) as AxiosAdapter

    const { httpClient } = createHttpClients({
      baseURL: 'http://gateway',
      cookie: 'megalith_access_token=expired; megalith_refresh_token=refresh',
      origin: 'https://chiu.wiki',
      onSetCookie: setCookies
    })

    const [first, second] = await Promise.all([
      httpClient.get('/protected'),
      httpClient.get('/protected')
    ])

    expect(first.data).toEqual({ data: { ok: true } })
    expect(second.data).toEqual({ data: { ok: true } })
    expect(refreshCalls).toBe(1)
    expect(protectedCalls).toBe(4)
    expect(setCookies).toHaveBeenCalledWith(['megalith_access_token=new-token; Path=/; HttpOnly'])
  })

  it('does not refresh a valid session that lacks permission', async () => {
    let refreshCalls = 0
    axios.defaults.adapter = vi.fn(async (config) => {
      if (config.url === '/token/refresh') {
        refreshCalls++
        return response(config)
      }
      throw forbidden(config)
    }) as AxiosAdapter

    const { httpClient } = createHttpClients({ baseURL: 'http://gateway' })

    await expect(httpClient.get('/forbidden')).rejects.toMatchObject({ response: { status: 403 } })
    expect(refreshCalls).toBe(0)
  })

  it.each([429, 502, 503, 504, 403, undefined])(
    'propagates a failed refresh (%s) without expiring the session',
    async (status) => {
      const onUnauthorized = vi.fn()
      const onError = vi.fn()
      const adapter = vi.fn(async (config: InternalAxiosRequestConfig) => {
        if (config.url !== '/token/refresh') throw unauthorized(config)
        throw new AxiosError(
          'unavailable',
          'ERR_NETWORK',
          config,
          undefined,
          status ? { ...response(config), status } : undefined
        )
      })
      axios.defaults.adapter = adapter
      const { httpClient } = createHttpClients({ onUnauthorized, onError })
      await expect(httpClient.get('/protected')).rejects.toThrow('unavailable')
      expect(adapter).toHaveBeenCalledTimes(2)
      expect(onUnauthorized).not.toHaveBeenCalled()
      expect(onError).toHaveBeenCalledOnce()
    }
  )

  it('notifies the app once when the refresh token is rejected', async () => {
    let refreshCalls = 0
    const onUnauthorized = vi.fn()
    axios.defaults.adapter = vi.fn(async (config) => {
      if (config.url === '/token/refresh') {
        refreshCalls++
        throw unauthorized(config)
      }
      throw unauthorized(config)
    }) as AxiosAdapter

    const { httpClient } = createHttpClients({
      baseURL: 'http://gateway',
      cookie: 'megalith_access_token=expired; megalith_refresh_token=expired',
      onUnauthorized
    })

    const results = await Promise.allSettled([httpClient.get('/protected'), httpClient.get('/two')])
    expect(results).toMatchObject(
      Array(2).fill({ status: 'rejected', reason: { response: { status: 401 } } })
    )
    expect(refreshCalls).toBe(1)
    expect(onUnauthorized).toHaveBeenCalledOnce()
  })
})
