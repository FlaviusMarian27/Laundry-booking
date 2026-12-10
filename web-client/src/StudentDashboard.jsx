import { useCallback, useEffect, useRef, useState } from 'react'
import { core, studentProfile } from './api'
import BookingPage from './BookingPage'
import { formatDate, labels, machineName, range, routePoll } from './display'
import { useMutation, usePage, useResource } from './hooks'
import { canStart, isActive } from './reservationState'
import { studentPages as pages } from './routes'
import StudentProfile, { ProfileAvatar } from './StudentProfile'
import { Confirm, Feedback, MachinePicker, Navigation, Resource, Status } from './ui'

export default function StudentDashboard({ account, onLogout }) {
  const userId = account.id
  const page = usePage(pages)
  const [selection, setSelection] = useState(null)
  const profile = useResource(studentProfile.get, userId)
  const [notice, setNotice] = useState('')
  const [updates, setUpdates] = useState([])
  const [now, setNow] = useState(Date.now)
  const previous = useRef(null)
  const machines = useResource(core.machines, '', routePoll)
  const loadBookings = useCallback(async (signal) => {
    const data = await core.bookings(userId, signal)
    if (!signal.aborted) {
      if (previous.current) {
        const changes = data.filter((booking) => previous.current.has(booking.id) && previous.current.get(booking.id) !== booking.status)
        if (changes.length) setUpdates(changes)
      }
      previous.current = new Map(data.map(({ id, status }) => [id, status]))
    }
    return data
  }, [userId])
  const bookings = useResource(loadBookings, userId, routePoll)

  useEffect(() => {
    const timer = window.setInterval(() => setNow(Date.now()), 1000)
    return () => window.clearInterval(timer)
  }, [])

  const equipment = machines.data || []
  const selectedMachine = equipment.find((machine) => machine.id === selection?.machineId)
  const firstName = profile.data?.firstName || account.name

  return <div className="app student-app">
    <header className="navbar">
      <a className="brand-link" href="#equipment" onClick={() => setSelection(null)}>🧺 Laundry Booking</a>
      <div className="account-controls">
        <ProfileAvatar profile={profile.data} />
        <span>Bună, {firstName}!</span><button className="sidebar-logout" onClick={onLogout}>Ieșire</button>
      </div>
    </header>
    <div onClick={(event) => { if (event.target.closest('a')) { setSelection(null); setNotice('') } }}>
      <Navigation pages={pages} page={page} className="student-nav" />
    </div>
    <div className="dashboard dashboard-messages" aria-live="polite">
      {notice && <p className="booking-notice">{notice}</p>}
      {updates.length > 0 && <div className="booking-notice">
        {updates.map((booking) => <p key={booking.id}>Rezervarea #{booking.id} · {labels[booking.status]}</p>)}
        <button className="secondary-btn" onClick={() => setUpdates([])}>Închide</button>
      </div>}
    </div>
    {page === 'equipment' && (selectedMachine ? <BookingPage key={selectedMachine.id} machine={selectedMachine}
      now={now} userId={userId} replacement={selection.replacement}
      onBack={() => { if (selection.replacement) window.location.hash = 'bookings'; setSelection(null) }}
      onCreated={(booking) => {
        setNotice(selection.replacement
          ? `Rezervarea #${booking.id} a fost creată. Pentru a elibera intervalul vechi, anulează rezervarea #${selection.replacement.id}.`
          : `Rezervarea #${booking.id} a fost confirmată.`)
        setSelection(null)
        void bookings.refresh()
        window.location.hash = 'bookings'
      }} /> : <Equipment machines={machines} onSelect={(machineId) => { setNotice(''); setSelection({ machineId }) }} />)}
    {(page === 'bookings' || page === 'history' || page === 'activity') && <Reservations key={page} page={page}
      bookings={bookings} machines={equipment} now={now} userId={userId}
      onReplace={(booking) => {
        setSelection({ machineId: booking.machineId, replacement: booking })
        window.location.hash = 'equipment'
      }} />}
    {(page === 'report' || page === 'feedback') && <StudentMessage key={page} fault={page === 'report'} userId={userId} machines={machines} />}
    {page === 'profile' && <main className="dashboard profile-page">
      <a className="back-button" href="#equipment">← Înapoi la echipamente</a>
      <h1>Profilul tău</h1>
      <Resource source={profile}>{(details) =>
        <StudentProfile profile={details} userId={userId} onSave={profile.refresh} onLogout={onLogout} />
      }</Resource>
    </main>}
  </div>
}

function Equipment({ machines, onSelect }) {
  return <main className="dashboard student-dashboard">
    <div className="student-intro"><h1>Spălătoria căminului</h1><p>Alege echipamentul și verifică intervalele libere.</p></div>
    <Resource source={machines} empty="Inventarul nu conține echipamente momentan.">{(items) =>
      ['WASHER', 'DRYER'].map((type) => {
        const group = items.filter((machine) => machine.type === type)
        if (!group.length) return null
        return <section className="equipment-section" key={type}>
          <div className="equipment-heading"><h2>{type === 'WASHER' ? 'Mașini de spălat' : 'Uscătoare'}</h2></div>
          <div className="machines-grid student-machines">{group.map((machine) => <article className="machine-card equipment-card" key={machine.id}>
            <div className={`appliance-art ${type === 'DRYER' ? 'dryer-art' : ''}`} aria-hidden="true">
              <div className="appliance-controls"><i /><i /><b /></div><div className="appliance-drum">≈</div>
            </div>
            <h3>{machine.name}</h3><p className="muted">Clădirea {machine.building}</p><Status value={machine.status} />
            <button className="primary-btn" disabled={machine.status !== 'AVAILABLE'} onClick={() => onSelect(machine.id)}>Vezi intervalele</button>
          </article>)}</div>
        </section>
      })}</Resource>
  </main>
}

function Reservations({ page, bookings, machines, now, userId, onReplace }) {
  const mutation = useMutation()
  const [cancelling, setCancelling] = useState(null)
  const [detail, setDetail] = useState(null)
  const selected = useResource((signal) => detail === null ? Promise.resolve(null) : core.booking(detail, signal), detail)
  const activity = page === 'activity'
  const history = page === 'history'
  const title = activity ? 'Activitatea rezervărilor' : history ? 'Istoricul rezervărilor' : 'Rezervările mele'

  function change(id, start) {
    void mutation.run(() => start ? core.start(id) : core.cancel(id), start ? 'Pornirea a fost confirmată.' : 'Rezervarea a fost anulată.',
      () => {
        setCancelling(null)
        void bookings.refresh()
        if (detail === id) void selected.refresh()
      }, () => {
        setCancelling(null)
        void bookings.refresh()
        if (detail === id) void selected.refresh()
      })
  }

  return <main className="dashboard reservations-page">
    <div className="section-heading"><h1>{title}</h1><button className="secondary-btn" onClick={bookings.refresh} disabled={bookings.loading}>Actualizează</button></div>
    {activity && <p className="muted">Starea rezervărilor este actualizată cât timp pagina este deschisă.</p>}
    <Feedback state={mutation} />
    <Resource source={bookings}>{(data) => {
      const mine = data.filter((booking) => booking.userId === userId && (activity || isActive(booking, now) !== history))
      if (!activity && !history) mine.sort((a, b) => Date.parse(a.startTime) - Date.parse(b.startTime))
      if (!mine.length) return <div className="reservation-empty"><h2>{history ? 'Nicio rezervare în istoric' : 'Nu există rezervări de afișat'}</h2><a href="#equipment">Vezi echipamentele</a></div>
      return <div className="reservation-list">{mine.map((booking) => <article className="reservation-card" key={booking.id}>
        <div className="reservation-card-heading"><h2>{machineName(machines, booking.machineId)} <small>#{booking.id}</small></h2><Status value={booking.status} /></div>
        <p>{range(booking)}</p>
        {booking.startedAt && <p>Pornită la {formatDate(booking.startedAt)}</p>}
        <div className="reservation-actions">
          <button className="secondary-btn" aria-expanded={detail === booking.id} onClick={() => setDetail(detail === booking.id ? null : booking.id)}>Detalii</button>
          {page === 'bookings' && canStart(booking, now) && <button className="primary-btn" disabled={mutation.busy || Boolean(bookings.error)}
            onClick={() => change(booking.id, true)}>Am început</button>}
          {booking.status === 'CREATED' && !activity && <>
            {!history && machines.some((machine) => machine.id === booking.machineId && machine.status === 'AVAILABLE') &&
              <button className="secondary-btn" disabled={mutation.busy || Boolean(bookings.error)} onClick={() => onReplace(booking)}>Alege alt interval</button>}
            <button className="reject-btn" disabled={mutation.busy || Boolean(bookings.error)} onClick={() => setCancelling(booking.id)}>Anulează</button>
          </>}
        </div>
        {detail === booking.id && <Resource source={selected}>{(item) => item?.userId === userId &&
          <p>Rezervarea #{item.id} · {range(item)} · {labels[item.status]}</p>}</Resource>}
      </article>)}</div>
    }}</Resource>
    {cancelling !== null && <Confirm title={`Anulezi rezervarea #${cancelling}?`} busy={mutation.busy}
      onClose={() => setCancelling(null)} onConfirm={() => change(cancelling, false)}>Intervalul va fi eliberat.</Confirm>}
  </main>
}

function StudentMessage({ fault, userId, machines }) {
  const [machine, setMachine] = useState('')
  const [message, setMessage] = useState('')
  const mutation = useMutation()
  const limit = fault ? 500 : 2000

  function submit(event) {
    event.preventDefault()
    const value = message.trim()
    if (!value || value.length > limit || (fault && !machines.data?.some(({ id }) => String(id) === machine))) return
    void mutation.run(() => fault ? core.report({ machineId: Number(machine), reportedBy: userId, description: value })
      : core.submitFeedback({ userId, message: value }), fault ? 'Defecțiunea a fost înregistrată.' : 'Feedback-ul a fost trimis.',
    () => setMessage(''))
  }

  return <main className="dashboard reservations-page">
    <h1>{fault ? 'Raportează o defecțiune' : 'Trimite feedback'}</h1>
    <form className="content-card entry-form" onSubmit={submit}>
      <fieldset disabled={mutation.busy}>
        {fault && <Resource source={machines} empty="Nu există echipamente disponibile pentru raportare.">{(items) =>
          <MachinePicker machines={items} value={machine} onChange={setMachine} required />}</Resource>}
        <label>{fault ? 'Descrierea defecțiunii' : 'Mesajul tău'}
          <textarea maxLength={limit} value={message} onChange={(event) => setMessage(event.target.value)} required rows={5} />
        </label>
        <p className="muted">{message.length} / {limit}</p>
        <button className="primary-btn" disabled={!message.trim() || (fault && (!machine || Boolean(machines.error)))}>{mutation.busy ? 'Se trimite…' : 'Trimite'}</button>
      </fieldset>
      <Feedback state={mutation} />
    </form>
  </main>
}
