import { api, apiErrorMessage } from '../api/client'
import { ConfirmDialog } from './ConfirmDialog'
import { useToast } from './Toast'
import { useState } from 'react'
import { ManagedChangeWarning } from './ManagedChangeWarning'
import type { ActionTarget } from '../utils/management'

interface Props {
  /** Full POST path, e.g. `/clusters/0/namespaces/ns/daemonsets/x/restart`. */
  endpoint: string
  resourceName: string
  target?: ActionTarget
  onRestarted?: () => void
}

/** Self-contained "Restart" button + confirm dialog, reusable across Deployment/StatefulSet/DaemonSet. */
export function RestartButton({ endpoint, resourceName, target, onRestarted }: Props) {
  const [open, setOpen] = useState(false)
  const toast = useToast()

  const restart = async () => {
    try {
      await api.post(endpoint)
      toast.success(`Rollout restart triggered for ${resourceName}`)
      onRestarted?.()
    } catch (e) {
      throw new Error(apiErrorMessage(e, 'Restart failed'))
    }
  }

  return (
    <>
      <button
        onClick={() => setOpen(true)}
        className="rounded-md border border-gray-300 dark:border-neutral-600 px-3 py-1.5 text-xs font-medium text-gray-700 dark:text-neutral-300
                   hover:bg-gray-50 dark:hover:bg-neutral-800 transition-colors"
      >
        Restart
      </button>
      <ConfirmDialog
        open={open}
        title={`Restart ${resourceName}`}
        message={
          <>
            This triggers a <span className="font-medium">rolling restart</span>: pods are replaced
            one by one. No downtime is expected if replicas &gt; 1 and probes are configured.
            {target && <div className="mt-3"><ManagedChangeWarning {...target} action="restart" /></div>}
          </>
        }
        confirmLabel="Restart"
        onConfirm={restart}
        onClose={() => setOpen(false)}
      />
    </>
  )
}
