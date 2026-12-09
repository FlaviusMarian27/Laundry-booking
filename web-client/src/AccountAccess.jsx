import { useState } from 'react'
import { auth } from './api'
import { useMutation } from './hooks'

export default function AccountAccess({ route, onLogin, expired }) {
  const registering = route === 'student-register'
  const [registeredEmail, setRegisteredEmail] = useState('')

  function registered(email) {
    setRegisteredEmail(email)
    window.location.replace('#login')
  }

  return <main className="role-page">
    <div className="role-container">
      <div className="brand-icon" aria-hidden="true">🧺</div>
      <h1>{registering ? 'Creează un cont' : 'Autentificare'}</h1>
      {expired && <p role="status">Sesiunea a expirat. Autentifică-te din nou pentru a continua.</p>}
      <AccountForm key={String(registering)} registering={registering} registeredEmail={registeredEmail}
        onRegistered={registered} onLogin={onLogin} />
    </div>
  </main>
}

function AccountForm({ registering, registeredEmail, onRegistered, onLogin }) {
  const mutation = useMutation()
  const [error, setError] = useState('')

  function submit(event) {
    event.preventDefault()
    const fields = Object.fromEntries(new FormData(event.currentTarget))
    if (registering) {
      const firstName = fields.firstName.trim()
      const lastName = fields.lastName.trim()
      const email = fields.email.trim()
      if (!firstName || !lastName || !fields.password.trim()) {
        setError('Completează numele, prenumele și parola.')
        return
      }
      if (fields.password !== fields.passwordConfirmation) {
        setError('Parolele introduse nu coincid.')
        return
      }
      setError('')
      void mutation.run(() => auth.register({
        firstName, lastName, email, password: fields.password, passwordConfirmation: fields.passwordConfirmation,
      }), '', () => onRegistered(email))
      return
    }
    const identifier = fields.identifier.trim()
    if (!identifier || !fields.password.trim()) {
      setError('Completează datele de autentificare.')
      return
    }
    setError('')
    void mutation.run(() => auth.login({ identifier, password: fields.password }), '', onLogin)
  }

  function reportInvalid(event) {
    const field = event.target
    if (field.validity.valueMissing) field.setCustomValidity('Completează acest câmp.')
    else if (field.validity.typeMismatch) field.setCustomValidity('Introdu o adresă de email validă.')
    else if (field.validity.tooShort) field.setCustomValidity('Parola trebuie să aibă cel puțin 8 caractere.')
  }

  return <form className="login-form access-message" onSubmit={submit} onInvalid={reportInvalid}
    onInput={(event) => {
      event.target.setCustomValidity('')
      setError('')
    }}>
    {!registering && registeredEmail && <p className="booking-notice" role="status">
      Contul a fost creat. Te poți autentifica acum.
    </p>}
    <fieldset disabled={mutation.busy}>
      {registering ? <>
        <label htmlFor="firstName">Prenume</label>
        <input id="firstName" name="firstName" autoComplete="given-name" maxLength={49} required />
        <label htmlFor="lastName">Nume</label>
        <input id="lastName" name="lastName" autoComplete="family-name" maxLength={49} required />
        <label htmlFor="email">Adresă de email</label>
        <input id="email" name="email" type="email" autoComplete="email" maxLength={255} required />
      </> : <>
        <label htmlFor="identifier">Adresă de email sau nume de utilizator</label>
        <input id="identifier" name="identifier" autoComplete="username" autoCapitalize="none" spellCheck={false}
          defaultValue={registeredEmail} maxLength={255} required />
      </>}
      <PasswordField name="password" label="Parolă" newPassword={registering} />
      {registering && <>
        <PasswordField name="passwordConfirmation" label="Confirmă parola" newPassword />
        <p className="muted" id="password-hint">Parola trebuie să aibă între 8 și 128 de caractere.</p>
      </>}
      {(error || mutation.error) && <p className="inline-error" role="alert">{error || mutation.error}</p>}
      <button className="primary-btn" type="submit">{mutation.busy ? 'Se trimite…'
        : registering ? 'Creează contul' : 'Autentifică-te'}</button>
    </fieldset>
    {registering ? <a href="#login">Ai deja cont? Autentifică-te</a>
      : <a className="secondary-btn" href="#student-register">Creează un cont</a>}
  </form>
}

function PasswordField({ name, label, newPassword }) {
  const [visible, setVisible] = useState(false)
  const toggleLabel = name === 'passwordConfirmation' ? 'Afișează confirmarea parolei' : 'Afișează parola'
  return <div className="password-field">
    <label htmlFor={name}>{label}</label>
    <div className="password-controls">
      <input id={name} name={name} type={visible ? 'text' : 'password'}
        autoComplete={newPassword ? 'new-password' : 'current-password'} required
        minLength={newPassword ? 8 : undefined} maxLength={128}
        aria-describedby={newPassword ? 'password-hint' : undefined} />
      <button type="button" className="secondary-btn" aria-controls={name} aria-pressed={visible}
        aria-label={toggleLabel} onClick={() => setVisible(!visible)}>{visible ? 'Ascunde' : 'Arată'}</button>
    </div>
  </div>
}
