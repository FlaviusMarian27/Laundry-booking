import { useState } from 'react'
import AgentPanel from './AgentPanel'
import { core, operations } from './api'
import { formatDate, labels, machineName, range, routePoll } from './display'
import { useMutation, usePage, useResource } from './hooks'
import { adminPages as pages } from './routes'
import { Confirm, Feedback, IdLookup, MachinePicker, Navigation, Resource, SelectField, Status } from './ui'

export default function AdminDashboard({ userId, onLogout }) {
  const page = usePage(pages)
  const machines = useResource(core.machines, '', routePoll)
  const equipment = machines.data || []

  return <div className="admin-layout">
    <aside className="sidebar">
      <h2>🧺 Laundry Booking</h2>
      <Navigation pages={pages} page={page} className="sidebar-nav" />
      <button className="sidebar-logout" onClick={onLogout}>Ieșire</button>
    </aside>
    <div className="admin-main">
      <header className="admin-header">
        <h1>{pages.find(([key]) => key === page)[1]}</h1>
        <span className="admin-profile">Administrator</span>
      </header>
      <main className="admin-content" key={page}>
        {page === 'dashboard' && <Overview machines={machines} />}
        {page === 'machines' && <MachineAdmin machines={machines} />}
        {page === 'reservations' && <BookingAdmin equipment={equipment} machines={machines} />}
        {page === 'faults' && <FaultAdmin machines={machines} />}
        {page === 'proposals' && <ProposalAdmin equipment={equipment} onDecision={machines.refresh} userId={userId} />}
        {page === 'assistant' && <AgentPanel equipment={equipment} />}
        {page === 'reviews' && <Reviews />}
        {page === 'system' && <System machines={machines} />}
      </main>
    </div>
  </div>
}

function Overview({ machines }) {
  const pending = useResource((signal) => core.proposals('PENDING', signal), 'PENDING', routePoll)
  const active = useResource(async (signal) => {
    const devices = await core.machines(signal)
    return (await Promise.all(devices.map(({ id }) => core.schedule(id, signal)))).flat().length
  }, '', routePoll)

  return <>
    <div className="stats-grid">
      <article className="stat-card"><h2>Echipamente</h2><Resource source={machines}>{(items) => <p>{items.length}</p>}</Resource></article>
      <article className="stat-card"><h2>În mentenanță</h2><Resource source={machines}>{(items) =>
        <p>{items.filter(({ status }) => status === 'MAINTENANCE').length}</p>}</Resource></article>
      <article className="stat-card"><h2>Rezervări active</h2><Resource source={active}>{(count) => <p>{count}</p>}</Resource></article>
      <article className="stat-card"><h2>Propuneri în așteptare</h2><Resource source={pending}>{(items) => <p>{items.length}</p>}</Resource></article>
    </div>
    <section className="content-card">
      <h2>Operațiuni</h2>
      <div className="quick-actions"><a className="secondary-btn" href="#machines">Vezi echipamentele</a>
        <a className="secondary-btn" href="#faults">Vezi defecțiunile</a>
        <a className="secondary-btn" href="#proposals">Verifică propunerile</a></div>
    </section>
  </>
}

function MachineAdmin({ machines }) {
  const [closing, setClosing] = useState(null)
  const mutation = useMutation()

  function close() {
    void mutation.run(() => core.closeMaintenance(closing.id), 'Mentenanța a fost închisă.',
      () => { setClosing(null); void machines.refresh() }, () => { setClosing(null); void machines.refresh() })
  }

  return <section className="content-card">
    <div className="section-heading"><h2>Inventar</h2><button className="secondary-btn" onClick={machines.refresh}>Actualizează</button></div>
    <Feedback state={mutation} />
    <Resource source={machines} empty="Inventarul nu conține echipamente.">{(items) => <div className="table-wrapper">
      <table><thead><tr><th>Echipament</th><th>Tip</th><th>Clădire</th><th>Stare</th><th>Acțiuni</th></tr></thead>
        <tbody>{items.map((machine) => <tr key={machine.id}>
          <td>{machine.name} <small>#{machine.id}</small></td><td>{labels[machine.type]}</td><td>{machine.building}</td><td><Status value={machine.status} /></td>
          <td>{machine.status === 'MAINTENANCE' && <button className="secondary-btn" onClick={() => setClosing(machine)}
            disabled={mutation.busy || Boolean(machines.error)}>Închide mentenanța</button>}</td>
        </tr>)}</tbody>
      </table>
    </div>}</Resource>
    {closing && <Confirm title={`Închizi mentenanța pentru ${closing.name}?`} busy={mutation.busy} onClose={() => setClosing(null)}
      onConfirm={close}>Echipamentul va redeveni disponibil pentru rezervări.</Confirm>}
  </section>
}

function BookingAdmin({ equipment, machines }) {
  const [query, setQuery] = useState({ mode: 'active', id: '' })
  const [cancelling, setCancelling] = useState(null)
  const mutation = useMutation()
  const { mode, id } = query
  const bookings = useResource(async (signal) => {
    if (mode === 'device') return id ? core.schedule(id, signal) : []
    if (mode === 'user') return id ? core.bookings(id, signal) : []
    if (mode === 'booking') return id ? [await core.booking(id, signal)] : []
    const items = await core.machines(signal)
    const lists = await Promise.all(items.map((machine) => core.schedule(machine.id, signal)))
    return lists.flat().sort((a, b) => Date.parse(a.startTime) - Date.parse(b.startTime))
  }, `${mode}:${id}`, routePoll)

  function cancel() {
    void mutation.run(() => core.cancel(cancelling.id), 'Rezervarea a fost anulată.',
      () => { setCancelling(null); void bookings.refresh() }, () => { setCancelling(null); void bookings.refresh() })
  }

  return <section className="content-card">
    <div className="section-heading"><h2>Consultă rezervările</h2><button className="secondary-btn" onClick={bookings.refresh}>Actualizează</button></div>
    <div className="filter-row">
      <SelectField label="Afișare" value={mode} onChange={(value) => setQuery({ mode: value, id: '' })}>
        <option value="active">Toate rezervările active</option><option value="device">Active după echipament</option>
        <option value="user">Istoric după ID utilizator</option><option value="booking">Detalii după ID rezervare</option>
      </SelectField>
      {mode === 'device' && <Resource source={machines}>{(items) =>
        <MachinePicker machines={items} value={id} onChange={(value) => setQuery({ mode, id: value })} />}</Resource>}
      {(mode === 'user' || mode === 'booking') && <IdLookup key={mode} label={mode === 'user' ? 'ID utilizator' : 'ID rezervare'}
        onLookup={(value) => {
          if (value === id) void bookings.refresh()
          else setQuery({ mode, id: value })
        }} />}
    </div>
    <Feedback state={mutation} />
    {(mode === 'active' || id) ? <Resource source={bookings} empty="Nu există rezervări pentru această selecție.">{(items) =>
      <div className="table-wrapper"><table>
        <thead><tr><th>Rezervare</th><th>Utilizator</th><th>Echipament</th><th>Interval</th><th>Stare</th><th>Acțiuni</th></tr></thead>
        <tbody>{items.map((booking) => <tr key={booking.id}>
          <td>#{booking.id}</td><td>#{booking.userId}</td><td>{machineName(equipment, booking.machineId)}</td>
          <td>{range(booking)}</td><td><Status value={booking.status} />{booking.startedAt && <p>Pornită la {formatDate(booking.startedAt)}</p>}</td>
          <td>{booking.status === 'CREATED' && <button className="reject-btn" onClick={() => setCancelling(booking)}
            disabled={mutation.busy || Boolean(bookings.error)}>Anulează</button>}</td>
        </tr>)}</tbody>
      </table></div>}</Resource> : <p className="muted">Alege filtrul pentru a afișa rezervările.</p>}
    {cancelling && <Confirm title={`Anulezi rezervarea #${cancelling.id}?`} busy={mutation.busy} onClose={() => setCancelling(null)}
      onConfirm={cancel}>Intervalul va fi eliberat pentru alți utilizatori.</Confirm>}
  </section>
}

function FaultAdmin({ machines }) {
  const [machine, setMachine] = useState('')
  const faults = useResource((signal) => machine ? core.faults(machine, signal) : Promise.resolve([]), machine, routePoll)
  return <section className="content-card">
    <div className="section-heading"><h2>Sesizări pe echipament</h2>{machine && <button className="secondary-btn" onClick={faults.refresh}>Actualizează</button>}</div>
    <Resource source={machines} empty="Nu există echipamente.">{(items) =>
      <MachinePicker machines={items} value={machine} onChange={setMachine} />}</Resource>
    {machine && <Resource source={faults} empty="Nu există defecțiuni raportate pentru acest echipament.">{(items) =>
      <ul className="record-list">{items.map((item) => <li key={item.id}>
        <p>{item.description}</p><small>Sesizarea #{item.id} · Utilizator #{item.reportedBy} · {formatDate(item.reportedAt)}</small>
      </li>)}</ul>}</Resource>}
  </section>
}

function ProposalAdmin({ userId, equipment, onDecision }) {
  const [status, setStatus] = useState('')
  const [selected, setSelected] = useState(null)
  const [choice, setChoice] = useState(null)
  const proposals = useResource((signal) => core.proposals(status, signal), status, routePoll)
  const detail = useResource((signal) => selected === null ? Promise.resolve(null) : core.proposal(selected, signal), selected, routePoll)
  const mutation = useMutation()

  function decide() {
    const approve = choice.action === 'approve'
    const refresh = () => {
      setChoice(null)
      void proposals.refresh()
      void detail.refresh()
      void onDecision()
    }
    void mutation.run(() => core[choice.action](choice.proposal.id, userId), approve ? 'Propunerea a fost aprobată.' : 'Propunerea a fost respinsă.', refresh, refresh)
  }

  return <section className="content-card">
    <div className="section-heading"><h2>Registrul propunerilor</h2><button className="secondary-btn" onClick={proposals.refresh}>Actualizează</button></div>
    <SelectField label="Stare" value={status} onChange={(value) => { setStatus(value); setSelected(null) }}>
      <option value="">Toate</option>{['PENDING', 'APPROVED', 'REJECTED'].map((value) => <option key={value} value={value}>{labels[value]}</option>)}
    </SelectField>
    <Feedback state={mutation} />
    <Resource source={proposals} empty="Nu există propuneri cu această stare.">{(items) =>
      items.map((proposal) => <article className="proposal-card" key={proposal.id}>
        <div className="proposal-top"><span className="proposal-type">{proposal.kind === 'MAINTENANCE' ? 'Mentenanță' : labels[proposal.kind]}</span>
          <Status value={proposal.status} /></div>
        <h3>{proposal.kind === 'MAINTENANCE' ? machineName(equipment, proposal.targetId) : `Utilizator #${proposal.targetId}`}</h3>
        <p>{proposal.reason}</p><small>#{proposal.id} · {formatDate(proposal.createdAt)} · Severitate {labels[proposal.severity]}</small>
        <div className="proposal-actions">
          <button className="secondary-btn" aria-expanded={selected === proposal.id} onClick={() => setSelected(selected === proposal.id ? null : proposal.id)}>Detalii</button>
          {proposal.status === 'PENDING' && <>
            <button className="approve-btn" disabled={mutation.busy || Boolean(proposals.error)} onClick={() => setChoice({ proposal, action: 'approve' })}>Aprobă</button>
            <button className="reject-btn" disabled={mutation.busy || Boolean(proposals.error)} onClick={() => setChoice({ proposal, action: 'reject' })}>Respinge</button>
          </>}
        </div>
        {selected === proposal.id && <Resource source={detail}>{(item) => item && <p className="muted">
          {item.decidedBy ? `Decizie luată de utilizatorul #${item.decidedBy} la ${formatDate(item.decidedAt)}.` : 'Propunerea așteaptă o decizie.'}
        </p>}</Resource>}
      </article>)}</Resource>
    {choice && <Confirm title={`${choice.action === 'approve' ? 'Aprobi' : 'Respingi'} propunerea #${choice.proposal.id}?`}
      busy={mutation.busy} onClose={() => setChoice(null)} onConfirm={decide}>
      {choice.action === 'approve' && (choice.proposal.kind === 'MAINTENANCE'
        ? 'Core va deschide mentenanța și va anula rezervările neîncepute care încă au un interval activ sau viitor.'
        : 'Core va înregistra decizia în istoricul propunerii.')}
    </Confirm>}
  </section>
}

function Reviews() {
  const feedback = useResource(core.feedback, '', routePoll)
  return <section className="content-card">
    <div className="section-heading"><h2>Mesajele studenților</h2><button className="secondary-btn" onClick={feedback.refresh}>Actualizează</button></div>
    <Resource source={feedback} empty="Nu există feedback înregistrat.">{(items) => <>
      <p>{items.filter(({ submittedAt }) => Date.parse(submittedAt) >= Date.now() - 7 * 86400000).length} mesaje în ultimele 7 zile</p>
      <ul className="record-list">{items.map((item) => <li key={item.id}>
        <p>{item.message}</p><small>Utilizator #{item.userId} · {formatDate(item.submittedAt)}</small>
      </li>)}</ul>
    </>}</Resource>
  </section>
}

function System({ machines }) {
  const projection = useResource(operations.machineCopy)
  const readiness = useResource(operations.readiness)
  return <div className="system-grid">
    <section className="content-card">
      <div className="section-heading"><h2>Core Service</h2><button className="secondary-btn" onClick={machines.refresh}>Verifică</button></div>
      <Resource source={machines}>{(items) => <p>Inventarul Core a răspuns · {items.length} echipamente</p>}</Resource>
    </section>
    <section className="content-card">
      <div className="section-heading"><h2>Proiecție MCP</h2><button className="secondary-btn" onClick={readiness.refresh}>Verifică</button></div>
      {readiness.status === 503 && <p>Proiecția nu este pregătită.</p>}
      <Resource source={readiness}>{(data) => <p>Stare · {data.status}</p>}</Resource>
    </section>
    <section className="content-card">
      <div className="section-heading"><h2>Proiecția echipamentelor</h2><button className="secondary-btn" onClick={projection.refresh}>Actualizează</button></div>
      <p className="muted">Copia serviciului de notificări se actualizează din Kafka.</p>
      <Resource source={projection} empty="Proiecția nu conține evenimente de echipament.">{(items) =>
        <ul className="record-list">{items.map((item) => <li key={item.machineId}>
          <strong>{machineName(machines.data || [], item.machineId)}</strong><p>{labels[item.status] || 'Stare necunoscută'} · {item.faultCount} defecțiuni</p>
          {item.lastFaultAt && <small>Ultima defecțiune · {formatDate(item.lastFaultAt)}</small>}
        </li>)}</ul>}</Resource>
    </section>
  </div>
}
