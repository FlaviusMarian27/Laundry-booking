import { useEffect, useState } from 'react'
import './App.css'
import './StudentDashboard.css'
import AccountAccess from './AccountAccess'
import AdminDashboard from './AdminDashboard'
import StudentDashboard from './StudentDashboard'
import { auth } from './api'
import { useHashRoute, useMutation } from './hooks'
import { homeForRole, roleForRoute } from './routes'
import { Feedback } from './ui'

function clearRoute() {
  window.history.replaceState(null, '', window.location.pathname + window.location.search)
}

export default function App() {
  const [session, setSession] = useState({ loading: true })
  const [attempt, setAttempt] = useState(0)
  const logout = useMutation()
  const route = useHashRoute()
  const account = session.account
  const requiredRole = roleForRoute(route)
  let destination
  if (!session.loading && !session.error) {
    if (!account && requiredRole) destination = 'login'
    else if (account && route && account.role !== requiredRole) destination = homeForRole(account.role)
  }

  useEffect(() => {
    if (destination) window.location.replace(`#${destination}`)
  }, [destination])

  useEffect(() => {
    const controller = new AbortController()
    auth.session(controller.signal).then((account) => {
      if (!controller.signal.aborted) setSession({ account })
    }).catch(() => {
      if (!controller.signal.aborted) setSession({ error: 'Sesiunea nu a putut fi verificată. Verifică dacă serviciul Core rulează.' })
    })
    return () => controller.abort()
  }, [attempt])

  useEffect(() => {
    if (!account) return
    function expire() {
      window.location.replace('#login')
      setSession((current) => current.account === account ? { account: null, expired: true } : current)
    }
    window.addEventListener('laundry-session-expired', expire)
    return () => window.removeEventListener('laundry-session-expired', expire)
  }, [account])

  function login(account) {
    clearRoute()
    setSession({ account })
  }

  function signOut() {
    void logout.run(auth.logout, '', () => {
      clearRoute()
      setSession({ account: null })
    })
  }

  if (session.loading || session.error) return <main className="role-page">
    <div className="role-container">
      <h1>Laundry Booking</h1>
      {session.error ? <>
        <p role="alert">{session.error}</p>
        <button className="secondary-btn" onClick={() => {
          setSession({ loading: true })
          setAttempt((value) => value + 1)
        }}>Reîncearcă</button>
      </> : <p role="status">Se verifică sesiunea…</p>}
    </div>
  </main>

  if (!account) return <AccountAccess route={destination || route} onLogin={login} expired={session.expired} />

  return <>
    {logout.busy && <p className="session-feedback" role="status">Se închide sesiunea…</p>}
    {logout.error && <div className="session-feedback"><Feedback state={logout} /></div>}
    {account.role === 'ADMIN'
      ? <AdminDashboard key={account.id} userId={account.id} onLogout={signOut} />
      : <StudentDashboard key={account.id} account={account} onLogout={signOut} />}
  </>
}
