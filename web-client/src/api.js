const env = import.meta.env ?? {}
const coreUrl = env.VITE_CORE_API_URL || '/api'

export async function request(base, path, { method = 'GET', body, signal, headers, credentials, allowEmpty = false } = {}) {
  const timeout = AbortSignal.timeout(10000)
  let response
  let payload
  try {
    response = await fetch(`${base.replace(/\/$/, '')}${path}`, {
      method,
      credentials,
      signal: signal ? AbortSignal.any([signal, timeout]) : timeout,
      headers: { Accept: 'application/json, application/problem+json', ...(body && { 'Content-Type': 'application/json' }), ...headers },
      body: body === undefined ? undefined : JSON.stringify(body),
    })
    if (response.headers.get('content-type')?.includes('json')) payload = await response.json()
  } catch (error) {
    if (signal?.aborted) throw error
    throw new Error(timeout.aborted ? 'Serviciul răspunde prea lent.' : 'Conexiunea cu serviciul a eșuat.', { cause: error })
  }
  if (!response.ok) {
    const error = new Error(payload?.detail || payload?.message || `Serviciul a răspuns cu eroarea HTTP ${response.status}.`)
    error.status = response.status
    throw error
  }
  if (response.status === 204 || (allowEmpty && payload === undefined)) return null
  if (payload === undefined) throw new Error('Serviciul a returnat un răspuns neașteptat.')
  return payload
}

function coreRequest(path, options) {
  return request(coreUrl, path, { ...options, credentials: 'include' })
}

async function write(path, body, { method = 'POST', allowEmpty } = {}) {
  const { token } = await coreRequest('/auth/csrf')
  return coreRequest(path, { method, body, allowEmpty, headers: { 'X-CSRF-TOKEN': token } })
}

async function sessionAware(promise) {
  try {
    return await promise
  } catch (error) {
    if (error.status === 401 && typeof window !== 'undefined') window.dispatchEvent(new Event('laundry-session-expired'))
    throw error
  }
}

function authenticatedAccount(account) {
  if (!Number.isSafeInteger(account?.id) || account.id < 1 || typeof account.name !== 'string'
      || !account.name.trim() || !['STUDENT', 'ADMIN'].includes(account.role)) {
    throw new Error('Serviciul Core a returnat date de autentificare nevalide.')
  }
  return account
}

export const auth = {
  session: async (signal) => {
    try {
      return authenticatedAccount(await coreRequest('/auth/session', { signal }))
    } catch (error) {
      if (error.status === 401) return null
      throw error
    }
  },
  register: (body) => write('/auth/register', body, { allowEmpty: true }),
  login: async (body) => authenticatedAccount(await write('/auth/login', body)),
  logout: () => write('/auth/logout'),
}

const get = (path, signal) => sessionAware(coreRequest(path, { signal }))
const post = (path, body) => sessionAware(write(path, body))
const id = encodeURIComponent

export const studentProfile = {
  get: (signal) => get('/auth/profile', signal),
  update: (body) => sessionAware(write('/auth/profile', body, { method: 'PUT' })),
}

export const core = {
  machines: (signal) => get('/machines', signal),
  schedule: (machine, signal) => get(`/machines/${id(machine)}/bookings`, signal),
  availability: (machine, signal) => get(`/machines/${id(machine)}/availability`, signal),
  closeMaintenance: (machine) => post(`/machines/${id(machine)}/maintenance/close`),
  bookings: (user, signal) => get(`/bookings?userId=${id(user)}`, signal),
  booking: (booking, signal) => get(`/bookings/${id(booking)}`, signal),
  reserve: (body) => post('/bookings', body),
  cancel: (booking) => post(`/bookings/${id(booking)}/cancel`),
  start: (booking) => post(`/bookings/${id(booking)}/start`),
  faults: (machine, signal) => get(`/faults?machineId=${id(machine)}`, signal),
  report: (body) => post('/faults', body),
  feedback: (signal) => get('/feedback', signal),
  submitFeedback: (body) => post('/feedback', body),
  proposals: (status, signal) => get(`/proposals${status ? `?status=${id(status)}` : ''}`, signal),
  proposal: (proposal, signal) => get(`/proposals/${id(proposal)}`, signal),
  approve: (proposal, decidedBy) => post(`/proposals/${id(proposal)}/approve`, { decidedBy }),
  reject: (proposal, decidedBy) => post(`/proposals/${id(proposal)}/reject`, { decidedBy }),
}

export const operations = {
  machineCopy: (signal) => request(env.VITE_NOTIFICATION_MACHINES_URL || '/operations/machines', '', { signal }),
  readiness: (signal) => request(env.VITE_MCP_READINESS_URL || '/operations/readiness', '', { signal }),
}
