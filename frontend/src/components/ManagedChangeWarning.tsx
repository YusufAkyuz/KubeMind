import { useManagement, useHelmReleaseManagement } from '../hooks/useManagement'
import { changeWarning, type ChangeAction, type ChangeWarning } from '../utils/management'
import { IconAlertTriangle, IconInfo } from './Icons'

interface Props {
  clusterId: string
  ns: string
  kind: string
  name: string
  action: Exclude<ChangeAction, 'helm'>
}

/**
 * Shown inside a write action's dialog when a GitOps tool or Helm owns the
 * object: what will actually happen to the change. A warning, never a block —
 * whether a write is allowed stays the cluster's decision.
 */
export function ManagedChangeWarning({ clusterId, ns, kind, name, action }: Props) {
  const { data } = useManagement(clusterId, ns, kind, name)
  return <WarningBox warning={changeWarning(data, action)} />
}

/** The same, for Helm release actions: is something else (Argo CD, Flux) deploying this release? */
export function HelmReleaseChangeWarning({ clusterId, ns, release }: { clusterId: string; ns: string; release: string }) {
  const { data } = useHelmReleaseManagement(clusterId, ns, release)
  return <WarningBox warning={changeWarning(data, 'helm')} />
}

function WarningBox({ warning }: { warning: ChangeWarning | null }) {
  if (!warning) return null
  const warn = warning.tone === 'warn'
  return (
    <div
      role={warn ? 'alert' : 'note'}
      className={`flex gap-2 rounded-md border px-3 py-2 text-xs leading-relaxed
                  ${warn
                    ? 'border-amber-200 dark:border-amber-500/30 bg-amber-50 dark:bg-amber-500/10 text-amber-900 dark:text-amber-200'
                    : 'border-sky-200 dark:border-sky-500/30 bg-sky-50 dark:bg-sky-500/10 text-sky-900 dark:text-sky-200'}`}
    >
      {warn
        ? <IconAlertTriangle className="w-4 h-4 shrink-0 mt-0.5 text-amber-600 dark:text-amber-400" />
        : <IconInfo className="w-4 h-4 shrink-0 mt-0.5 text-sky-600 dark:text-sky-400" />}
      <span className="break-words">{warning.text}</span>
    </div>
  )
}
