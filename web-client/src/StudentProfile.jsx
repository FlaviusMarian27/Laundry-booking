import { useState } from 'react'
import { studentProfile } from './api'
import { useMutation } from './hooks'
import { readLegacyProfile } from './profileStorage'
import { Feedback } from './ui'

const fields = [
  ['firstName', 'Prenume', 49], ['lastName', 'Nume', 49], ['faculty', 'Facultate', 100],
  ['specialization', 'Profil / specializare', 100], ['academicYear', 'An universitar', 100], ['dorm', 'Cămin', 100],
]
const validPhoto = /^data:image\/(?:jpeg|png|webp);base64,/

export function ProfileAvatar({ profile, large = false }) {
  if (!profile) return null
  const className = large ? 'profile-avatar large-avatar' : 'profile-avatar'
  const initials = [profile.firstName, profile.lastName]
    .map((name) => Array.from(name?.trim() || '')[0] || '').join('').toLocaleUpperCase('ro-RO')
  return validPhoto.test(profile.photo || '')
    ? <img className={className} src={profile.photo} alt={large ? 'Fotografia de profil' : ''} />
    : <span className={className} aria-hidden="true">{initials}</span>
}

export default function StudentProfile({ profile, userId, onSave, onLogout }) {
  const [draft, setDraft] = useState(() => ({ ...profile, ...readLegacyProfile(userId, profile) }))
  const [error, setError] = useState('')
  const mutation = useMutation()

  function photoChanged(event) {
    const file = event.target.files?.[0]
    if (!file) return
    if (!['image/jpeg', 'image/png', 'image/webp'].includes(file.type) || file.size > 1500000) {
      setError('Alege o imagine JPG, PNG sau WebP de maximum 1,5 MB.')
      return
    }
    const reader = new FileReader()
    reader.onload = () => { setDraft((old) => ({ ...old, photo: reader.result })); setError('') }
    reader.onerror = () => setError('Imaginea nu a putut fi citită.')
    reader.readAsDataURL(file)
  }

  function submit(event) {
    event.preventDefault()
    const update = Object.fromEntries(fields.map(([key]) => [key, (draft[key] || '').trim()]))
    if (!update.firstName || !update.lastName) {
      setError('Completează prenumele și numele.')
      return
    }
    setError('')
    void mutation.run(() => studentProfile.update({ ...update, photo: draft.photo || '' }), 'Profilul a fost salvat.', (saved) => {
      setDraft(saved)
      void onSave()
    })
  }

  return <>
    <p className="profile-full-name">{[profile.firstName, profile.lastName].filter(Boolean).join(' ')}</p>
    <form className="profile-form" onSubmit={submit}>
      <fieldset className="profile-editor" disabled={mutation.busy}>
        <div className="photo-editor">
          <ProfileAvatar profile={draft} large />
          <label>Fotografie de profil<input type="file" accept="image/jpeg,image/png,image/webp" onChange={photoChanged} /></label>
          {draft.photo && <button type="button" className="text-button" onClick={() => {
            setDraft({ ...draft, photo: '' })
            setError('')
          }}>Elimină fotografia</button>}
        </div>
        <div className="profile-fields">
          {fields.map(([key, label, maxLength]) => <label key={key}>{label}
            <input name={key} maxLength={maxLength} value={draft[key] || ''} required={key === 'firstName' || key === 'lastName'}
              onChange={(event) => { setDraft({ ...draft, [key]: event.target.value }); setError('') }} />
          </label>)}
          <label>Adresă de email<input type="email" value={profile.email} readOnly /></label>
          {profile.username && <label>Nume de utilizator<input value={profile.username} readOnly /></label>}
        </div>
        {error && <p className="inline-error" role="alert">{error}</p>}
        <Feedback state={mutation} />
        <button className="primary-btn" type="submit">{mutation.busy ? 'Se salvează…' : 'Salvează profilul'}</button>
      </fieldset>
    </form>
    <div className="profile-logout">
      <button className="reject-btn" onClick={onLogout}>Deconectează-te</button>
    </div>
  </>
}
