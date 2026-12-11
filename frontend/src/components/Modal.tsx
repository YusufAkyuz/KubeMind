import type { ReactNode } from 'react'
import { useEffect } from 'react'
import { createPortal } from 'react-dom'
import { IconX } from './Icons'

interface Props {
  open: boolean
  title: string
  onClose: () => void
  children: ReactNode
  wide?: boolean
}

export function Modal({ open, title, onClose, children, wide }: Props) {
  useEffect(() => {
    if (!open) return
    // Captured and stopped, so Escape closes only this dialog and not also the
    // drawer or chat panel behind it, which listen for the same key.
    const handler = (e: KeyboardEvent) => {
      if (e.key !== 'Escape') return
      e.stopImmediatePropagation()
      onClose()
    }
    document.addEventListener('keydown', handler, true)
    return () => document.removeEventListener('keydown', handler, true)
  }, [open, onClose])

  if (!open) return null

  // In <body>, because the drawer is transformed: `fixed` inside it would mean
  // the drawer's box, not the screen. Above the drawer (z-41) and the chat panel
  // (z-45), below toasts (z-50).
  return createPortal(
    <div className="fixed inset-0 z-[46] flex items-center justify-center p-4">
      <div className="absolute inset-0 bg-black/40" onClick={onClose} aria-hidden="true" />
      <div
        role="dialog"
        aria-modal="true"
        aria-label={title}
        className={`relative bg-white dark:bg-neutral-900 rounded-xl shadow-xl w-full ${wide ? 'max-w-3xl' : 'max-w-md'}
                    max-h-[85vh] flex flex-col`}
      >
        <div className="flex items-center justify-between px-5 py-4 border-b border-gray-200 dark:border-neutral-800 shrink-0">
          <h2 className="text-sm font-semibold text-gray-900 dark:text-neutral-100">{title}</h2>
          <button
            onClick={onClose}
            className="p-1 rounded-md text-gray-400 dark:text-neutral-500 hover:text-gray-600 dark:hover:text-neutral-300 hover:bg-gray-100 dark:hover:bg-neutral-800 transition-colors"
            aria-label="Close"
          >
            <IconX className="w-4 h-4" />
          </button>
        </div>
        <div className="px-5 py-4 overflow-y-auto">{children}</div>
      </div>
    </div>,
    document.body,
  )
}
