import { useState } from 'react'
import { api, apiErrorMessage } from '../api/client'
import { useToast } from './Toast'
import { IconTerminal } from './Icons'

interface Props {
  clusterId: string
  ns: string
  name: string
  /** Which Service port; the backend picks the first TCP one when left out. */
  port?: number
  label?: string
}

interface OpenedSession {
  sessionId: string
  /** The session's own origin (a one-time handoff link) when the install has
   *  a forward domain configured, else a path under this origin. */
  url: string
}

/**
 * Opens an HTTP tunnel to a Service's backing pod (see PortForwardController)
 * and opens it in a new tab. Same trust tier as the Cluster Terminal — every
 * session open/close is audited backend-side. Idle sessions are swept
 * automatically; nothing to clean up client-side.
 */
export function ForwardServiceButton({ clusterId, ns, name, port, label = 'Forward' }: Props) {
  const [loading, setLoading] = useState(false)
  const toast = useToast()

  const openTunnel = async () => {
    setLoading(true)
    try {
      const path = `/clusters/${clusterId}/namespaces/${ns}/services/${name}/forward`
      const res = port === undefined
        ? await api.post<OpenedSession>(path)
        : await api.post<OpenedSession>(path, null, { params: { port } })
      window.open(res.data.url, '_blank', 'noopener,noreferrer')
    } catch (e) {
      toast.error(apiErrorMessage(e, 'Could not forward this service'))
    } finally {
      setLoading(false)
    }
  }

  return (
    <button
      onClick={openTunnel}
      disabled={loading}
      title={`Open a tunnel to ${port === undefined ? "this service" : `port ${port}`} in a new tab`}
      className="inline-flex items-center gap-1.5 rounded-md border border-gray-300 dark:border-neutral-600 px-3 py-1.5 text-xs font-medium
                 text-gray-700 dark:text-neutral-300 hover:bg-gray-50 dark:hover:bg-neutral-800 disabled:opacity-50 disabled:cursor-not-allowed transition-colors"
    >
      <IconTerminal className="w-3.5 h-3.5" />
      {loading ? 'Opening…' : label}
    </button>
  )
}
