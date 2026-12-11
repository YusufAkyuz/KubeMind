import type { ManagedBy } from '../types/k8s'
import { IconGitBranch, IconHelm } from './Icons'
import { toolLabel } from '../utils/management'

/**
 * A list row's owner at a glance — read from the object's own markers, so it's
 * free for every row. The drawer's ManagementCard has the full story (policy,
 * whether manual changes are reverted).
 */
export function ManagedByBadge({ managedBy }: { managedBy?: ManagedBy | null }) {
  if (!managedBy) return null
  const gitOps = managedBy.tool !== 'Helm'
  return (
    <span
      title={`Managed by ${toolLabel(managedBy.tool)} — ${managedBy.kind} ${managedBy.namespace ? `${managedBy.namespace}/` : ''}${managedBy.name}`}
      className={`ml-2 inline-flex items-center gap-1 rounded px-1.5 py-0.5 text-[10px] font-medium align-middle whitespace-nowrap
                  ${gitOps
                    ? 'bg-violet-50 text-violet-700 dark:bg-violet-500/10 dark:text-violet-300'
                    : 'bg-sky-50 text-sky-700 dark:bg-sky-500/10 dark:text-sky-300'}`}
    >
      {gitOps ? <IconGitBranch className="w-3 h-3" /> : <IconHelm className="w-3 h-3" />}
      {toolLabel(managedBy.tool)}
    </span>
  )
}
