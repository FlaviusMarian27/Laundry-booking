import { useCallback, useEffect, useEffectEvent, useRef, useState, useSyncExternalStore } from 'react'

const subscribe = (notify) => {
  window.addEventListener('hashchange', notify)
  return () => window.removeEventListener('hashchange', notify)
}
const hash = () => window.location.hash.slice(1)

export function useHashRoute() {
  return useSyncExternalStore(subscribe, hash)
}

export function usePage(pages) {
  const page = useHashRoute()
  return pages.some(([key]) => key === page) ? page : pages[0][0]
}

export function useResource(load, key = '', interval = 0) {
  const [snapshot, setSnapshot] = useState(null)
  const refreshRef = useRef(null)
  const loadLatest = useEffectEvent(load)
  const refresh = useCallback(() => refreshRef.current?.(), [])
  useEffect(() => {
    let active
    let disposed = false
    async function read() {
      if (disposed) return
      active?.abort()
      const controller = new AbortController()
      active = controller
      setSnapshot((previous) => ({
        key, data: previous?.key === key ? previous.data : undefined, loading: true, error: '',
      }))
      try {
        const data = await loadLatest(controller.signal)
        if (!controller.signal.aborted) setSnapshot({ key, data, loading: false, error: '' })
      } catch (error) {
        if (!controller.signal.aborted) {
          setSnapshot((previous) => ({ ...previous, loading: false, error: error.message, status: error.status }))
        }
      }
    }
    refreshRef.current = read
    void read()
    const timer = interval && window.setInterval(() => {
      if (!document.hidden) void read()
    }, interval)
    if (interval) window.addEventListener('focus', read)
    return () => {
      disposed = true
      active?.abort()
      window.clearInterval(timer)
      window.removeEventListener('focus', read)
      refreshRef.current = null
    }
  }, [key, interval])
  const state = snapshot?.key === key ? snapshot : { data: undefined, loading: true, error: '' }
  return { ...state, refresh }
}

export function useMutation() {
  const lock = useRef(false)
  const mounted = useRef(false)
  const [state, setState] = useState({ busy: false, error: '', notice: '' })
  useEffect(() => {
    mounted.current = true
    return () => { mounted.current = false }
  }, [])

  async function run(action, notice, onSuccess, onFailure) {
    if (lock.current) return
    lock.current = true
    setState({ busy: true, error: '', notice: '' })
    try {
      const result = await action()
      if (!mounted.current) return
      onSuccess?.(result)
      setState({ busy: false, error: '', notice })
    } catch (error) {
      if (!mounted.current) return
      onFailure?.(error)
      const uncertain = error.status === undefined || error.status >= 500
      setState({
        busy: false, notice: '',
        error: uncertain ? `${error.message} Verifică rezultatul înainte să trimiți din nou.` : error.message,
      })
    } finally {
      lock.current = false
    }
  }
  return { ...state, run }
}
