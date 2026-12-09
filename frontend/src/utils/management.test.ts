import { describe, it, expect } from 'vitest'
import { changeWarning, manualChangesSummary, ownerLabel, sourceLabel } from './management'
import type { Management } from '../types/k8s'

const argo = (over: Partial<Management> = {}): Management => ({
  tool: 'ArgoCD',
  ownerKind: 'Application',
  ownerNamespace: 'argocd',
  ownerName: 'kubemind',
  via: null,
  source: { repoUrl: 'https://charts.example.com', path: null, chart: 'kubemind', revision: '0.5.1' },
  policy: { autoSync: true, selfHeal: true, prune: false, suspended: false, interval: null },
  syncStatus: 'Synced',
  resourceStatus: 'Synced',
  ignoredFields: [],
  manualChanges: 'REVERTED_AUTOMATICALLY',
  consoleUrl: null,
  ...over,
})

/** What the confirm dialog tells someone about to change an object a tool owns. */
describe('changeWarning', () => {
  it('says nothing for an unmanaged object or while the lookup is pending', () => {
    expect(changeWarning(undefined, 'edit')).toBeNull()
    expect(changeWarning(argo({ tool: null, manualChanges: 'KEPT' }), 'edit')).toBeNull()
  })

  it('warns that a self-healing owner reverts the change, and says where it belongs', () => {
    const w = changeWarning(argo(), 'edit')!
    expect(w.tone).toBe('warn')
    expect(w.text).toContain('Argo CD (Application argocd/kubemind) self-heals this object')
    expect(w.text).toContain('reverted within minutes')
    expect(w.text).toContain('https://charts.example.com · chart kubemind · @ 0.5.1')
  })

  it('says a deleted object comes back', () => {
    expect(changeWarning(argo(), 'delete')!.text).toContain('it will recreate it within minutes')
    expect(changeWarning(argo({ manualChanges: 'OVERWRITTEN_ON_NEXT_SYNC' }), 'delete')!.text).toContain('next sync recreates it')
  })

  it('lets a scale through quietly when the owner ignores the replica count', () => {
    const w = changeWarning(argo({ ignoredFields: ['/spec/replicas'] }), 'scale')!
    expect(w.tone).toBe('info')
    expect(w.text).toContain('ignores the replica count')
    // …but not for an edit, which can touch anything.
    expect(changeWarning(argo({ ignoredFields: ['/spec/replicas'] }), 'edit')!.tone).toBe('warn')
  })

  it('treats a restart as happening, with only a note about drift', () => {
    expect(changeWarning(argo(), 'restart')!.tone).toBe('info')
  })

  it('covers sync-only, suspended, plain Helm and unreadable policies', () => {
    expect(changeWarning(argo({ manualChanges: 'OVERWRITTEN_ON_NEXT_SYNC' }), 'edit')!.text).toContain('until its next sync')
    expect(changeWarning(argo({ tool: 'Flux', ownerKind: 'Kustomization', manualChanges: 'KEPT_WHILE_SUSPENDED' }), 'edit')!.tone).toBe('info')
    const helm = changeWarning(argo({ tool: 'Helm', ownerKind: 'Release', ownerName: 'redis', manualChanges: 'OVERWRITTEN_ON_NEXT_UPGRADE' }), 'edit')!
    expect(helm.text).toContain('Part of Helm release redis')
    expect(changeWarning(argo({ manualChanges: 'UNKNOWN', policy: null }), 'edit')!.tone).toBe('warn')
  })

  it('warns a helm upgrade of a release that Argo CD deploys, but not of one Helm owns', () => {
    expect(changeWarning(argo(), 'helm')!.text).toContain('This release is deployed by Argo CD')
    expect(changeWarning(argo({ tool: 'Helm', manualChanges: 'OVERWRITTEN_ON_NEXT_UPGRADE' }), 'helm')).toBeNull()
  })
})

describe('labels', () => {
  it('names the owner and the source', () => {
    expect(ownerLabel(argo())).toBe('Application argocd/kubemind')
    expect(ownerLabel(argo({ tool: 'Helm', ownerName: 'redis' }))).toBe('Helm release redis')
    expect(sourceLabel(argo({ source: null }))).toBeNull()
    expect(manualChangesSummary(argo())).toBe('Manual changes are reverted by Argo CD within minutes.')
  })
})
