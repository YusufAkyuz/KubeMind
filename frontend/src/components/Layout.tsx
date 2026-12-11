import { useState } from 'react'
import type { ReactNode } from 'react'
import { Sidebar } from './Sidebar'
import { IconMenu, Logo } from './Icons'
import { useTerminalPanel } from '../terminal/TerminalPanelContext'
import { useRightReserve } from '../layout/RightReserveContext'

interface Props {
  children: ReactNode
}

export function Layout({ children }: Props) {
  const [open, setOpen] = useState(false)
  const terminalPanel = useTerminalPanel()
  const reservedBottom = terminalPanel.sessions.length > 0 ? (terminalPanel.isMinimized ? 40 : terminalPanel.height) : 0
  const rightReserve = useRightReserve()

  return (
    <div className="flex h-screen bg-neutral-50 dark:bg-neutral-950 overflow-hidden">
      {/* ── Desktop sidebar ───────────────────────────────────────────────── */}
      <div className="hidden lg:block shrink-0">
        <Sidebar />
      </div>

      {/* ── Mobile sidebar ────────────────────────────────────────────────── */}
      {/* Backdrop */}
      <div
        aria-hidden="true"
        className={`fixed inset-0 z-20 bg-black/50 lg:hidden transition-opacity duration-200
                    ${open ? 'opacity-100' : 'opacity-0 pointer-events-none'}`}
        onClick={() => setOpen(false)}
      />
      {/* Drawer */}
      <div
        className={`fixed inset-y-0 left-0 z-30 lg:hidden transform transition-transform duration-200 ease-in-out
                    ${open ? 'translate-x-0' : '-translate-x-full'}`}
      >
        <Sidebar onClose={() => setOpen(false)} />
      </div>

      {/* ── Content area ──────────────────────────────────────────────────── */}
      <div className="flex flex-col flex-1 min-w-0 overflow-hidden">
        {/* Mobile top bar */}
        <header className="lg:hidden flex items-center gap-3 h-14 px-4 bg-neutral-900 shrink-0">
          <button
            onClick={() => setOpen(true)}
            className="p-1.5 rounded-lg text-neutral-400 hover:bg-neutral-800 hover:text-neutral-200 transition-colors"
            aria-label="Open navigation"
          >
            <IconMenu />
          </button>
          <div className="flex items-center gap-2">
            <Logo className="w-6 h-6" />
            <span className="text-[15px] font-semibold tracking-tight text-white">KubeMind</span>
          </div>
        </header>

        <main className="flex-1 overflow-y-auto" style={{ paddingBottom: reservedBottom }}>
          {/* pb-24 keeps pagination/footers clear of the floating chat launcher */}
          <div className="px-4 py-6 pb-24 sm:px-6 lg:px-8 max-w-screen-2xl mx-auto">
            {children}
          </div>
        </main>
      </div>

      {/* Reserves room for any open right-anchored panel (AI chat, detail drawer — see
          layout/RightReserveContext.tsx) so it pushes content aside instead of covering
          it. Full-width overlay on mobile instead. */}
      <div
        className="hidden lg:block shrink-0 transition-[width] duration-200 ease-in-out"
        style={{ width: rightReserve.reservedWidth }}
        aria-hidden="true"
      />
    </div>
  )
}
