import { useEffect, useId, useRef, useState } from 'react'
import { labels } from './display'

export function Status({ value }) {
  const tone = ['AVAILABLE', 'APPROVED', 'STARTED'].includes(value) ? 'success'
    : ['CANCELLED', 'REJECTED', 'NO_SHOW'].includes(value) ? 'danger' : 'warning'
  return <span className={`status-badge ${tone}`}>{labels[value] || value}</span>
}

export function Navigation({ pages, page, className }) {
  return <nav className={className} aria-label="Navigare principală">
    {pages.map(([key, label]) => <a key={key} href={`#${key}`} aria-current={page === key ? 'page' : undefined}
      className={page === key ? 'nav-item active' : 'nav-item'}>{label}</a>)}
  </nav>
}

export function Resource({ source, empty, children }) {
  return <>
    {source.loading && source.data === undefined && <p role="status">Se încarcă…</p>}
    {source.error && <div className="inline-error" role="alert">
      <p>{source.error}{source.data !== undefined && ' Sunt afișate ultimele date disponibile.'}</p>
      <button className="secondary-btn" onClick={source.refresh}>Reîncearcă</button>
    </div>}
    {source.data !== undefined && (Array.isArray(source.data) && source.data.length === 0 && empty ? <p className="muted">{empty}</p> : children(source.data))}
  </>
}

export function Feedback({ state }) {
  return <>
    {state.error && <p className="inline-error" role="alert">{state.error}</p>}
    {state.notice && <p className="booking-notice" role="status">{state.notice}</p>}
  </>
}

export function Confirm({ title, children, onConfirm, onClose, busy }) {
  const dialog = useRef(null)
  const titleId = useId()
  useEffect(() => {
    const element = dialog.current
    element.showModal()
    return () => element.close()
  }, [])
  return <dialog ref={dialog} aria-labelledby={titleId} onCancel={(event) => {
    event.preventDefault()
    if (!busy) onClose()
  }}>
    <h2 id={titleId}>{title}</h2>
    {children && <p>{children}</p>}
    <div className="reservation-actions">
      <button className="secondary-btn" onClick={onClose} disabled={busy}>Înapoi</button>
      <button className="reject-btn" onClick={onConfirm} disabled={busy}>{busy ? 'Se trimite…' : 'Confirmă'}</button>
    </div>
  </dialog>
}

export function SelectField({ label, value, onChange, required, children }) {
  const fieldId = useId()
  return <div className="select-field">
    <label htmlFor={fieldId}>{label}</label>
    <select id={fieldId} value={value} required={required} onChange={(event) => onChange(event.target.value)}>{children}</select>
  </div>
}

export function MachinePicker({ machines, value, onChange, required = false }) {
  return <SelectField label="Echipament" value={value} required={required} onChange={onChange}>
      <option value="">Alege un echipament</option>
      {machines.map((machine) => <option key={machine.id} value={machine.id}>{machine.name} · Clădirea {machine.building}</option>)}
  </SelectField>
}

export function IdLookup({ label, onLookup }) {
  const [value, setValue] = useState('')
  return <form className="inline-form" onSubmit={(event) => {
    event.preventDefault()
    if (/^[1-9]\d{0,18}$/.test(value) && BigInt(value) <= 9223372036854775807n) onLookup(value)
    else event.currentTarget.elements.id.reportValidity()
  }}>
    <label>{label}<input name="id" inputMode="numeric" pattern="[1-9][0-9]{0,18}" required value={value}
      onChange={(event) => {
        const input = event.target
        input.setCustomValidity(/^\d+$/.test(input.value) && BigInt(input.value) > 9223372036854775807n ? 'ID-ul depășește limita acceptată.' : '')
        setValue(input.value)
      }} /></label>
    <button className="secondary-btn" type="submit">Caută</button>
  </form>
}
