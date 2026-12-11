import { useEffect, useRef, useState } from 'react'
import type { Dispatch, MouseEvent as ReactMouseEvent, SetStateAction } from 'react'
import { useTerminalPanel } from './TerminalPanelContext'
import type { TerminalSession } from './TerminalPanelContext'
import { useWsTerminal } from '../hooks/useWsTerminal'
import type { TerminalConnState } from '../hooks/useWsTerminal'
import { IconChevronDown, IconTerminal, IconX } from '../components/Icons'
import { useRightReserve } from '../layout/RightReserveContext'

function buildWsUrl(session: TerminalSession): string {
  if (session.type === 'pod') {
    return `/ws/exec?clusterId=${session.clusterId}&ns=${encodeURIComponent(session.ns)}`
      + `&pod=${encodeURIComponent(session.pod)}&container=${encodeURIComponent(session.container)}`
  }
  if (session.type === 'node') {
    return `/ws/exec-node?clusterId=${session.clusterId}&node=${encodeURIComponent(session.nodeName)}`
  }
  return `/ws/exec-cluster?clusterId=${session.clusterId}`
}

function tabLabel(session: TerminalSession): string {
  if (session.type === 'pod') return session.pod
  if (session.type === 'node') return session.nodeName
  return 'Cluster Terminal'
}

function riskMessage(session: TerminalSession): string | null {
  if (session.type === 'node') return `Privileged shell with full host access to ${session.nodeName}.`
  if (session.type === 'cluster') return 'Grants cluster-admin for this session — commands aren’t individually audited.'
  return null
}

/**
 * Bottom-docked, IDE-style terminal panel with a Chrome-like tab strip — each
 * tab is an independent pod/node/cluster session. Mounted once at the App root
 * (see App.tsx), not inside any page's <Layout>: that's what lets every tab's
 * xterm/WebSocket instance survive navigating to another page, and keeps every
 * background tab's connection alive while you're looking at a different one.
 */
export function TerminalPanel() {
  const { sessions, activeId, isMinimized, height, activate, closeSession, toggleMinimize, setHeight, setContainer } = useTerminalPanel()
  const rightReserve = useRightReserve()
  const dragState = useRef<{ startY: number; startHeight: number } | null>(null)
  const [connStates, setConnStates] = useState<Record<string, TerminalConnState>>({})

  if (sessions.length === 0) return null

  const activeSession = sessions.find((s) => s.id === activeId) ?? sessions[0]

  const onDragStart = (e: ReactMouseEvent) => {
    dragState.current = { startY: e.clientY, startHeight: height }
    const onMove = (ev: MouseEvent) => {
      if (!dragState.current) return
      setHeight(dragState.current.startHeight + (dragState.current.startY - ev.clientY))
    }
    const onUp = () => {
      dragState.current = null
      window.removeEventListener('mousemove', onMove)
      window.removeEventListener('mouseup', onUp)
    }
    window.addEventListener('mousemove', onMove)
    window.addEventListener('mouseup', onUp)
  }

  const activeConnState = connStates[activeSession.id]

  return (
    <div
      className="scheme-dark fixed bottom-0 left-0 lg:left-64 right-0 lg:right-[var(--dock-right)] z-40 flex flex-col bg-neutral-950 border-t border-neutral-800 shadow-[0_-4px_24px_rgba(0,0,0,0.3)]"
      style={{
        height: isMinimized ? 40 : height,
        // Ends where an open drawer or chat panel begins.
        '--dock-right': rightReserve.reservedWidth,
      } as React.CSSProperties}
    >
      {!isMinimized && (
        <div
          onMouseDown={onDragStart}
          className="h-1.5 shrink-0 cursor-row-resize hover:bg-blue-600/60 transition-colors"
          title="Drag to resize"
        />
      )}

      {/* Tab strip */}
      <div className="flex items-stretch h-10 border-b border-neutral-800 bg-neutral-900 shrink-0 overflow-x-auto">
        {sessions.map((s) => (
          <button
            key={s.id}
            onClick={() => activate(s.id)}
            className={`group flex items-center gap-2 px-3 border-r border-neutral-800 text-xs shrink-0 max-w-[180px] transition-colors ${
              s.id === activeSession.id ? 'bg-neutral-950 text-neutral-200' : 'text-neutral-500 hover:bg-neutral-800/60 hover:text-neutral-300'
            }`}
          >
            <span className={`w-1.5 h-1.5 rounded-full shrink-0 ${
              connStates[s.id] === 'connected' ? 'bg-emerald-400'
              : connStates[s.id] === 'connecting' ? 'bg-amber-400 animate-pulse' : 'bg-neutral-600'}`} />
            <span className="truncate">{tabLabel(s)}</span>
            <span
              role="button"
              tabIndex={-1}
              onClick={(e) => { e.stopPropagation(); closeSession(s.id) }}
              className="shrink-0 p-0.5 rounded text-neutral-600 opacity-0 group-hover:opacity-100 hover:text-neutral-200 hover:bg-neutral-700 transition-opacity"
              title="Close"
            >
              <IconX className="w-3 h-3" />
            </span>
          </button>
        ))}

        <div className="ml-auto flex items-center gap-3 px-3 shrink-0">
          {activeConnState && (
            <span className="text-[10px] text-neutral-500 uppercase tracking-wide">
              {activeConnState === 'connected' ? 'Connected' : activeConnState === 'connecting' ? 'Connecting…' : 'Closed'}
            </span>
          )}
          <button
            onClick={toggleMinimize}
            title={isMinimized ? 'Restore' : 'Minimize'}
            className="p-1 rounded text-neutral-500 hover:text-neutral-200 hover:bg-neutral-800 transition-colors"
          >
            <IconChevronDown className={`w-3.5 h-3.5 transition-transform ${isMinimized ? 'rotate-180' : ''}`} />
          </button>
        </div>
      </div>

      {/* One mounted view per session — hidden (not unmounted) when inactive, so
          every tab keeps its own live terminal/WebSocket in the background. */}
      {!isMinimized && sessions.map((s) => (
        <TerminalSessionView
          key={s.id}
          session={s}
          active={s.id === activeSession.id}
          setConnStates={setConnStates}
          setContainer={setContainer}
        />
      ))}
    </div>
  )
}

function TerminalSessionView({ session, active, setConnStates, setContainer }: {
  session: TerminalSession
  active: boolean
  // Both setters are referentially stable across renders (a useState setter, and a
  // useCallback-wrapped context method) — that stability is what makes the effect below
  // safe. Passing a freshly-created inline closure here instead (as this used to) reruns
  // the effect on every render and loops forever ("Maximum update depth exceeded").
  setConnStates: Dispatch<SetStateAction<Record<string, TerminalConnState>>>
  setContainer: (id: string, container: string) => void
}) {
  const [confirmed, setConfirmed] = useState(false)
  const requiresConfirm = session.type !== 'pod'
  const connected = !requiresConfirm || confirmed
  const wsUrl = connected ? buildWsUrl(session) : null
  const { termElRef, connState } = useWsTerminal(wsUrl, connected)

  useEffect(() => {
    setConnStates((prev) => ({ ...prev, [session.id]: connState }))
  }, [connState, session.id, setConnStates])
  // A closed connection reported before the user ever confirmed shouldn't happen,
  // but if the session is reset (e.g. reopened), require confirming again.
  useEffect(() => { setConfirmed(false) }, [session.id])

  if (!connected) {
    return (
      <div className={active ? 'flex-1 min-h-0 flex flex-col' : 'hidden'}>
        <div className="flex-1 min-h-0 flex items-center justify-center px-6">
          <div className="max-w-md text-center space-y-3">
            <p className="text-sm text-amber-300">{riskMessage(session)}</p>
            <button
              onClick={() => setConfirmed(true)}
              className="rounded-md bg-amber-600 px-4 py-2 text-sm font-medium text-white hover:bg-amber-700 transition-colors"
            >
              I understand the risk — Connect
            </button>
          </div>
        </div>
      </div>
    )
  }

  return (
    <div className={active ? 'flex-1 min-h-0 flex flex-col' : 'hidden'}>
      {session.type === 'pod' && session.containers.length > 1 && (
        <div className="flex items-center gap-2 px-3 py-1.5 border-b border-neutral-800 bg-neutral-900 shrink-0">
          <IconTerminal className="w-3 h-3 text-neutral-600 shrink-0" />
          <span className="text-[11px] text-neutral-500">{session.ns}/{session.pod}</span>
          <select
            value={session.container}
            onChange={(e) => setContainer(session.id, e.target.value)}
            className="ml-auto h-6 rounded-md border border-neutral-700 bg-neutral-800 px-1.5 text-xs text-neutral-200
                       focus:outline-none focus:ring-1 focus:ring-blue-500"
          >
            {session.containers.map((c) => <option key={c} value={c}>{c}</option>)}
          </select>
        </div>
      )}
      <div ref={termElRef} className="flex-1 min-h-0 overflow-hidden p-2" />
    </div>
  )
}
