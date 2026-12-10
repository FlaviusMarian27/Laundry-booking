import { useState } from 'react'
import { core } from './api'
import { formatDate, labels, routePoll } from './display'
import { useMutation, useResource } from './hooks'
import { dateKey, HOUR, hourlySlots, localInput, parseLocal, validateInterval } from './reservationState'
import { Feedback, Resource } from './ui'

const timeFormat = new Intl.DateTimeFormat('ro-RO', { hour: '2-digit', minute: '2-digit', timeZoneName: 'shortOffset' })

export default function BookingPage({ machine, userId, now, replacement, onBack, onCreated }) {
  const schedule = useResource((signal) => core.availability(machine.id, signal), machine.id, routePoll)
  const mutation = useMutation()
  const [day, setDay] = useState(() => dateKey(new Date(now)))
  const [custom, setCustom] = useState(false)
  const [slot, setSlot] = useState(null)
  const [from, setFrom] = useState('')
  const [to, setTo] = useState('')
  const [validation, setValidation] = useState('')
  const start = custom ? parseLocal(from) : slot ?? NaN
  const end = custom ? parseLocal(to) : start + HOUR
  const intervalError = validateInterval(start, end, schedule.data || [], now)

  function submit(event) {
    event.preventDefault()
    if (!schedule.data || schedule.error || machine.status !== 'AVAILABLE') return
    const problem = validateInterval(start, end, schedule.data)
    setValidation(problem)
    if (problem) return
    void mutation.run(() => core.reserve({
      userId, machineId: machine.id, startTime: new Date(start).toISOString(), endTime: new Date(end).toISOString(),
    }), '', onCreated, schedule.refresh)
  }

  return <main className="dashboard booking-page">
    <button className="back-button" onClick={onBack} disabled={mutation.busy}>← Înapoi</button>
    <h1>{replacement ? 'Rezervă un interval nou' : 'Alege un interval'}</h1>
    <p className="muted">{machine.name} · {labels[machine.type]} · Clădirea {machine.building}</p>
    {replacement && <p>Rezervarea #{replacement.id} va fi păstrată. După confirmarea intervalului nou o poți anula separat din lista de rezervări.</p>}
    <form className="booking-layout" onSubmit={submit}>
      <section className="time-panel" aria-label="Intervalul rezervării">
        <fieldset className="booking-options" disabled={mutation.busy}>
          <div className="section-heading">
            <h2>{custom ? 'Interval personalizat' : 'Intervale de o oră'}</h2>
            <button type="button" className="secondary-btn" onClick={() => {
              if (!custom && slot !== null) {
                setFrom(localInput(new Date(slot)))
                setTo(localInput(new Date(slot + HOUR)))
              }
              setCustom(!custom)
              setValidation('')
            }}>{custom ? 'Vezi intervalele de o oră' : 'Alege altă durată'}</button>
          </div>
          <p className="muted">Orele sunt afișate în fusul browserului ({Intl.DateTimeFormat().resolvedOptions().timeZone}).</p>
          {custom ? <>
            <label>Început<input type="datetime-local" value={from} required onChange={(event) => {
              setFrom(event.target.value)
              setValidation('')
            }} /></label>
            <label>Sfârșit<input type="datetime-local" value={to} required onChange={(event) => {
              setTo(event.target.value)
              setValidation('')
            }} /></label>
          </> : <label>Data<input type="date" value={day} min={dateKey(new Date(now))} required onChange={(event) => {
            setDay(event.target.value)
            setSlot(null)
            setValidation('')
          }} /></label>}
          <Resource source={schedule}>{(bookings) => !custom && day && <>
            <p className="muted">Intervalele închise sunt deja ocupate sau au trecut.</p>
            <div className="time-grid">{hourlySlots(day).map((time) => <button key={time} type="button"
              disabled={Boolean(validateInterval(time, time + HOUR, bookings, now)) || machine.status !== 'AVAILABLE'}
              aria-pressed={slot === time} onClick={() => { setSlot(time); setValidation('') }}>
              <strong>{timeFormat.format(time)}</strong><span>– {timeFormat.format(time + HOUR)}</span>
            </button>)}</div>
          </>}</Resource>
        </fieldset>
      </section>
      <aside className="booking-summary">
        <h2>Rezervarea ta</h2>
        <p>{machine.name}</p>
        <dl><div><dt>Început</dt><dd>{Number.isFinite(start) ? formatDate(start) : 'Alege o oră'}</dd></div>
          <div><dt>Sfârșit</dt><dd>{Number.isFinite(end) ? formatDate(end) : 'Alege o oră'}</dd></div></dl>
        {machine.status !== 'AVAILABLE' && <p className="inline-error" role="alert">Echipamentul este în mentenanță.</p>}
        {(validation || ((custom ? from && to : slot !== null) && intervalError)) && <p role="alert" className="inline-error">{validation || intervalError}</p>}
        <Feedback state={mutation} />
        <button className="primary-btn" disabled={mutation.busy || !schedule.data || Boolean(schedule.error || intervalError) || machine.status !== 'AVAILABLE'}>
          {mutation.busy ? 'Se trimite…' : 'Confirmă rezervarea'}
        </button>
      </aside>
    </form>
  </main>
}
