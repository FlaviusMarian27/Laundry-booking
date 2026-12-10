export const studentPages = [
  ['equipment', 'Echipamente'], ['bookings', 'Rezervările mele'], ['history', 'Istoric'], ['activity', 'Activitate'],
  ['report', 'Raportează o defecțiune'], ['feedback', 'Feedback'], ['profile', 'Profil'],
]

export const adminPages = [
  ['dashboard', 'Prezentare generală'], ['machines', 'Echipamente'], ['reservations', 'Rezervări'],
  ['faults', 'Defecțiuni'], ['proposals', 'Propuneri AI'], ['assistant', 'Asistent AI'], ['reviews', 'Feedback'], ['system', 'Sistem'],
]

const privateRoutes = new Map([
  ...studentPages.map(([page]) => [page, 'STUDENT']),
  ...adminPages.map(([page]) => [page, 'ADMIN']),
])

export const roleForRoute = (route) => privateRoutes.get(route)
export const homeForRole = (role) => role === 'ADMIN' ? adminPages[0][0] : studentPages[0][0]
