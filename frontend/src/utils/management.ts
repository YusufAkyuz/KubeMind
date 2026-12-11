import type { ManagedBy, Management } from '../types/k8s'

/** The object being acted on — lets the dialog say if Argo CD, Flux or Helm will undo the change. */
export interface ActionTarget {
  clusterId: string
  ns: string
  kind: string
  name: string
}

export type ChangeAction = 'scale' | 'restart' | 'edit' | 'delete' | 'helm'

export interface ChangeWarning {
  /** warn: the change won't last or fights the owner. info: worth knowing, not a problem. */
  tone: 'warn' | 'info'
  text: string
}

export function toolLabel(tool: ManagedBy['tool']): string {
  return tool === 'ArgoCD' ? 'Argo CD' : tool
}

/** "Application argocd/kubemind", "Helm release redis". */
export function ownerLabel(m: Pick<Management, 'tool' | 'ownerKind' | 'ownerNamespace' | 'ownerName'>): string {
  if (m.tool === 'Helm') return `Helm release ${m.ownerName}`
  return `${m.ownerKind} ${m.ownerNamespace ? `${m.ownerNamespace}/` : ''}${m.ownerName}`
}

/** "https://git.example.com/apps.git · path web · @ main" — where the lasting change belongs. */
export function sourceLabel(m: Management): string | null {
  const s = m.source
  if (!s) return null
  const parts = [
    s.repoUrl,
    s.path ? `path ${s.path}` : null,
    s.chart ? `chart ${s.chart}` : null,
    s.revision ? `@ ${s.revision}` : null,
  ].filter(Boolean)
  return parts.length ? parts.join(' · ') : null
}

function ignoresReplicas(m: Management): boolean {
  return m.ignoredFields.some((f) => f === '/spec/replicas' || f === '.spec.replicas')
}

/**
 * What a manual change does to an object some tool owns, for the action about
 * to be taken — or null when there's nothing to say (unmanaged, still loading).
 * The text is what the user reads in the confirm dialog, so it says what will
 * happen, not how the policy is configured.
 */
export function changeWarning(m: Management | undefined, action: ChangeAction): ChangeWarning | null {
  if (!m || !m.tool || m.manualChanges === 'KEPT') return null
  const tool = toolLabel(m.tool)
  const owner = ownerLabel(m)
  const where = sourceLabel(m)
  const inGit = where ? ` Make the lasting change in ${where}.` : ''

  if (action === 'helm') {
    if (m.tool === 'Helm') return null
    return {
      tone: 'warn',
      text: `This release is deployed by ${tool} (${owner}). Upgrading or rolling it back here fights ${tool}: `
        + (m.manualChanges === 'REVERTED_AUTOMATICALLY'
          ? 'it will put back what Git says within minutes.'
          : 'its next sync overwrites the result.')
        + inGit,
    }
  }

  if (action === 'scale' && ignoresReplicas(m)) {
    return { tone: 'info', text: `${tool} (${owner}) ignores the replica count of this object, so this scale sticks.` }
  }

  switch (m.manualChanges) {
    case 'REVERTED_AUTOMATICALLY':
      if (action === 'delete') {
        return { tone: 'warn', text: `${tool} (${owner}) self-heals this object: it will recreate it within minutes.${inGit}` }
      }
      if (action === 'restart') {
        return {
          tone: 'info',
          text: `The pods restart as asked, but ${tool} (${owner}) self-heals this object and may undo the restart annotation, rolling the pods once more.`,
        }
      }
      return { tone: 'warn', text: `${tool} (${owner}) self-heals this object: your change will be reverted within minutes.${inGit}` }
    case 'OVERWRITTEN_ON_NEXT_SYNC':
      return {
        tone: 'warn',
        text: action === 'delete'
          ? `${tool} (${owner}) manages this object: its next sync recreates it.${inGit}`
          : `${tool} (${owner}) manages this object: the change lasts only until its next sync, and shows as drift until then.${inGit}`,
      }
    case 'OVERWRITTEN_ON_NEXT_UPGRADE':
      return {
        tone: 'info',
        text: action === 'delete'
          ? `Part of ${owner}: the next helm upgrade puts it back.`
          : `Part of ${owner}: the next helm upgrade overwrites this change. Change the release's values to keep it.`,
      }
    case 'KEPT_WHILE_SUSPENDED':
      return { tone: 'info', text: `${tool} (${owner}) is suspended, so this change stays — until it's resumed and reconciles it away.` }
    case 'UNKNOWN':
      return { tone: 'warn', text: `${tool} (${owner}) manages this object, but its sync policy couldn't be read: the change may be reverted.` }
    default:
      return null
  }
}

/** One sentence for the drawer card: what a manual change does, whatever the action. */
export function manualChangesSummary(m: Management): string | null {
  if (!m.tool) return null
  const tool = toolLabel(m.tool)
  switch (m.manualChanges) {
    case 'REVERTED_AUTOMATICALLY':
      return `Manual changes are reverted by ${tool} within minutes.`
    case 'OVERWRITTEN_ON_NEXT_SYNC':
      return `Manual changes last until ${tool}'s next sync overwrites them.`
    case 'OVERWRITTEN_ON_NEXT_UPGRADE':
      return 'Manual changes last until the next helm upgrade overwrites them.'
    case 'KEPT_WHILE_SUSPENDED':
      return `${tool} is suspended: manual changes stay until it's resumed.`
    case 'UNKNOWN':
      return `${tool}'s sync policy couldn't be read — manual changes may be reverted.`
    default:
      return null
  }
}
