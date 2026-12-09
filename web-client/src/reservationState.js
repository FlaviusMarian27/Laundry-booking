export const HOUR = 3600000
const pad = (value) => String(value).padStart(2, '0')
export const dateKey = (date) => `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())}`
export const localInput = (date) => `${dateKey(date)}T${pad(date.getHours())}:${pad(date.getMinutes())}`

export function parseLocal(value) {
  const date = new Date(value)
  return value && Number.isFinite(date.getTime()) && localInput(date) === value ? date.getTime() : NaN
}

export function hourlySlots(day) {
  const start = new Date(`${day}T00:00`)
  const next = new Date(start)
  next.setDate(start.getDate() + 1)
  const slots = []
  for (let time = start.getTime(); time < next.getTime(); time += HOUR) slots.push(time)
  return slots
}

export function overlaps(schedule, start, end) {
  return schedule.some((booking) => start < Date.parse(booking.endTime) && end > Date.parse(booking.startTime))
}

export function validateInterval(start, end, schedule, now = Date.now()) {
  if (!Number.isFinite(start) || !Number.isFinite(end)) return 'Alege o dată și o oră valide.'
  if (start <= now) return 'Ora de început trebuie să fie în viitor.'
  if (end <= start) return 'Ora de sfârșit trebuie să fie după ora de început.'
  if (overlaps(schedule, start, end)) return 'Intervalul se suprapune cu o rezervare existentă.'
  return ''
}

export function isActive(booking, now = Date.now()) {
  return ['CREATED', 'STARTED'].includes(booking.status) && Date.parse(booking.endTime) > now
}

export function canStart(booking, now = Date.now()) {
  return booking.status === 'CREATED' && Date.parse(booking.startTime) <= now && now < Date.parse(booking.endTime)
}
