const supplementalFields = ['faculty', 'specialization', 'academicYear', 'dorm', 'photo']

export function readLegacyProfile(userId, profile) {
  if (supplementalFields.some((key) => profile[key] != null)) return {}
  try {
    const saved = JSON.parse(localStorage.getItem(`laundry-profile-v1-${userId}`) || '{}')
    return Object.fromEntries(supplementalFields.filter((key) => typeof saved?.[key] === 'string').map((key) => [key, saved[key]]))
  } catch {
    return {}
  }
}
