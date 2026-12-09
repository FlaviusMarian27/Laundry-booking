export const routePoll = 30000

export const labels = {
  AVAILABLE: 'Disponibilă', MAINTENANCE: 'În mentenanță',
  WASHER: 'Spălare', DRYER: 'Uscare',
  CREATED: 'Rezervată', STARTED: 'Pornită', CANCELLED: 'Anulată', NO_SHOW: 'Neprezentare',
  PENDING: 'În așteptare', APPROVED: 'Aprobată', REJECTED: 'Respinsă',
  PENALTY: 'Penalizare', LOW: 'Scăzută', MEDIUM: 'Medie', HIGH: 'Ridicată',
}

const dateFormatter = new Intl.DateTimeFormat('ro-RO', { dateStyle: 'medium', timeStyle: 'short' })
export const formatDate = (date) => date ? dateFormatter.format(new Date(date)) : '—'
export const range = ({ startTime, endTime }) => `${formatDate(startTime)} – ${formatDate(endTime)}`
export const machineName = (machines, id) => machines.find((machine) => machine.id === id)?.name || `Echipament #${id}`
