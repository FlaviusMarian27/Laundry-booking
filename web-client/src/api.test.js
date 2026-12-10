import { test } from 'node:test'
import assert from 'node:assert/strict'
import { auth, core, request, studentProfile } from './api.js'

test('uses the controller paths, queries and JSON DTOs', async (context) => {
  const calls = context.mock.method(globalThis, 'fetch', async (path) =>
    Response.json(path === '/api/auth/csrf' ? { token: 'csrf-test' } : { id: 8 }))
  await core.bookings('2')
  await core.schedule(1)
  await core.availability(1)
  await core.reserve({ userId: 2, machineId: 1, startTime: '2026-12-10T09:00:00Z', endTime: '2026-12-10T10:00:00Z' })
  await core.start(8)
  await core.cancel(8)
  await core.report({ machineId: 1, reportedBy: 2, description: 'Leak' })
  await core.faults(1)
  await core.submitFeedback({ userId: 2, message: 'Test' })
  await core.proposals('PENDING')
  await core.approve(3, 1)
  await core.reject(4, 1)
  await core.closeMaintenance(1)
  const requests = calls.mock.calls.map(({ arguments: args }) => args)
  for (const [index, [, options]] of requests.entries()) {
    assert.equal(options.credentials, 'include')
    if (options.method === 'POST') {
      assert.equal(requests[index - 1][0], '/api/auth/csrf')
      assert.equal(options.headers['X-CSRF-TOKEN'], 'csrf-test')
    }
  }
  assert.deepEqual(requests.filter(([path]) => path !== '/api/auth/csrf')
    .map(([path, options]) => [path, options.method, options.body && JSON.parse(options.body)]), [
    ['/api/bookings?userId=2', 'GET', undefined],
    ['/api/machines/1/bookings', 'GET', undefined],
    ['/api/machines/1/availability', 'GET', undefined],
    ['/api/bookings', 'POST', { userId: 2, machineId: 1, startTime: '2026-12-10T09:00:00Z', endTime: '2026-12-10T10:00:00Z' }],
    ['/api/bookings/8/start', 'POST', undefined],
    ['/api/bookings/8/cancel', 'POST', undefined],
    ['/api/faults', 'POST', { machineId: 1, reportedBy: 2, description: 'Leak' }],
    ['/api/faults?machineId=1', 'GET', undefined],
    ['/api/feedback', 'POST', { userId: 2, message: 'Test' }],
    ['/api/proposals?status=PENDING', 'GET', undefined],
    ['/api/proposals/3/approve', 'POST', { decidedBy: 1 }],
    ['/api/proposals/4/reject', 'POST', { decidedBy: 1 }],
    ['/api/machines/1/maintenance/close', 'POST', undefined],
  ])
})

test('handles anonymous sessions, empty registration and logout responses', async (context) => {
  const calls = context.mock.method(globalThis, 'fetch', async (path) => {
    if (path === '/api/auth/csrf') return Response.json({ token: 'csrf-test' })
    if (path === '/api/auth/session') return Response.json({}, { status: 401 })
    return new Response(null, { status: path === '/api/auth/register' ? 201 : 204 })
  })
  assert.equal(await auth.session(), null)
  assert.equal(await auth.register({ email: 'student@example.test' }), null)
  assert.equal(await auth.logout(), null)
  assert.deepEqual(calls.mock.calls.map(({ arguments: [path] }) => path), [
    '/api/auth/session', '/api/auth/csrf', '/api/auth/register', '/api/auth/csrf', '/api/auth/logout',
  ])
})

test('requires a valid backend identity for sign-in and session restoration', async (context) => {
  const account = { id: 21, name: 'Student Test', role: 'STUDENT' }
  let identity = account
  context.mock.method(globalThis, 'fetch', async (path) =>
    Response.json(path === '/api/auth/csrf' ? { token: 'csrf-test' } : identity))

  assert.deepEqual(await auth.session(), account)
  assert.deepEqual(await auth.login({ identifier: 'student@example.test', password: 'test-password' }), account)
  identity = { ...account, role: 'UNKNOWN' }
  await assert.rejects(auth.session(), /date de autentificare nevalide/)
  identity = { role: 'ADMIN' }
  await assert.rejects(auth.login({ identifier: 'admin', password: 'test-password' }), /date de autentificare nevalide/)
})

test('reads and updates the signed-in profile using credentials and a CSRF token', async (context) => {
  const profile = { firstName: 'Ana Maria', lastName: 'Pop' }
  const calls = context.mock.method(globalThis, 'fetch', async (path) =>
    Response.json(path === '/api/auth/csrf' ? { token: 'csrf-test' } : profile))
  assert.deepEqual(await studentProfile.get(), profile)
  assert.deepEqual(await studentProfile.update(profile), profile)
  const [[getPath, read], , [putPath, write]] = calls.mock.calls.map(({ arguments: args }) => args)
  assert.equal(getPath, '/api/auth/profile')
  assert.equal(putPath, getPath)
  assert.equal(read.credentials, 'include')
  assert.equal(write.credentials, 'include')
  assert.equal(write.method, 'PUT')
  assert.equal(write.headers['X-CSRF-TOKEN'], 'csrf-test')
  assert.deepEqual(JSON.parse(write.body), profile)
})

test('surfaces ProblemDetail and HTTP status', async (context) => {
  context.mock.method(globalThis, 'fetch', async () => Response.json(
    { detail: 'Machine is already booked', status: 409 },
    { status: 409, headers: { 'Content-Type': 'application/problem+json' } },
  ))
  await assert.rejects(request('/api', '/bookings'), { message: 'Machine is already booked', status: 409 })
})

test('reports an HTML proxy fallback as an invalid response', async (context) => {
  context.mock.method(globalThis, 'fetch', async () => new Response('<html></html>', {
    headers: { 'Content-Type': 'text/html' },
  }))
  await assert.rejects(request('/api', '/machines'), /răspuns neașteptat/)
})
