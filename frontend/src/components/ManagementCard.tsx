import type { ReactNode } from 'react'
import { useHelmReleaseManagement, useManagement } from '../hooks/useManagement'
import type { Management } from '../types/k8s'
import { manualChangesSummary, ownerLabel, toolLabel } from '../utils/management'
import { IconExternalLink, IconGitBranch, IconHelm } from './Icons'

interface Props {
  clusterId: string
  namespace: string
  kind: string
  name: string
}

/**
 * "Who manages this?" at the top of a resource's drawer: the owning Argo CD
 * Application / Flux object / Helm release, where its desired state comes
 * from, and what happens to a change made here. Renders nothing for an
 * unmanaged object, while loading, or if the lookup fails — it's context, not
 * something the drawer depends on.
 */
export function ManagementCard({ clusterId, namespace, kind, name }: Props) {
  const { data } = useManagement(clusterId, namespace, kind, name)
  if (!data?.tool) return null
  return <ManagementDetails m={data} />
}

export function ManagementDetails({ m }: { m: Management }) {
  if (!m.tool) return null
  const gitOps = m.tool !== 'Helm'
  const summary = manualChangesSummary(m)
  const reverts = m.manualChanges === 'REVERTED_AUTOMATICALLY' || m.manualChanges === 'UNKNOWN'

  return (
    <section
      aria-label="Managed by"
      className="mb-3 rounded-lg border border-violet-200 dark:border-violet-500/30 bg-violet-50/60 dark:bg-violet-500/5 px-3 py-2.5"
    >
      <div className="flex items-center justify-between gap-2">
        <p className="flex items-center gap-1.5 text-xs font-semibold text-violet-900 dark:text-violet-200">
          {gitOps ? <IconGitBranch className="w-3.5 h-3.5" /> : <IconHelm className="w-3.5 h-3.5" />}
          Managed by {toolLabel(m.tool)}
        </p>
        {m.consoleUrl && /^https?:\/\//i.test(m.consoleUrl) && (
          <a
            href={m.consoleUrl}
            target="_blank"
            rel="noopener noreferrer"
            className="inline-flex items-center gap-1 text-[11px] font-medium text-violet-700 dark:text-violet-300 hover:underline"
          >
            Open in {toolLabel(m.tool)} <IconExternalLink className="w-3 h-3" />
          </a>
        )}
      </div>

      <dl className="mt-1.5 space-y-0.5 text-xs">
        <Row label="Owner"><span className="font-mono">{ownerLabel(m)}</span></Row>
        {m.via && <Row label="Through"><span className="font-mono">{m.via}</span></Row>}
        {m.source && <SourceRow m={m} />}
        {m.policy && (
          <Row label="Policy">
            <span className="flex flex-wrap gap-1">
              {m.policy.suspended
                ? <Chip tone="muted">Suspended</Chip>
                : <>
                    <Chip tone={m.policy.autoSync ? 'on' : 'muted'}>Auto-sync {m.policy.autoSync ? 'on' : 'off'}</Chip>
                    {m.tool === 'ArgoCD' && <Chip tone={m.policy.selfHeal ? 'on' : 'muted'}>Self-heal {m.policy.selfHeal ? 'on' : 'off'}</Chip>}
                    {m.policy.prune && <Chip tone="on">Prune</Chip>}
                  </>}
              {m.policy.interval && <Chip tone="muted">every {m.policy.interval}</Chip>}
            </span>
          </Row>
        )}
        {(m.syncStatus || m.resourceStatus) && (
          <Row label="Status">
            {m.syncStatus && <StatusText value={m.syncStatus} />}
            {m.resourceStatus && m.resourceStatus !== m.syncStatus && (
              <span className="text-gray-500 dark:text-neutral-400"> · this object <StatusText value={m.resourceStatus} /></span>
            )}
          </Row>
        )}
        {m.ignoredFields.length > 0 && (
          <Row label="Ignores"><span className="font-mono">{m.ignoredFields.join(', ')}</span></Row>
        )}
      </dl>

      {summary && (
        <p className={`mt-2 text-[11px] ${reverts ? 'text-amber-700 dark:text-amber-400 font-medium' : 'text-violet-800 dark:text-violet-300'}`}>
          {summary}
        </p>
      )}
    </section>
  )
}

function SourceRow({ m }: { m: Management }) {
  const s = m.source!
  const repoIsLink = !!s.repoUrl && /^https?:\/\//i.test(s.repoUrl)
  return (
    <Row label="Source">
      <span className="break-all">
        {s.repoUrl && (repoIsLink
          ? <a href={s.repoUrl} target="_blank" rel="noopener noreferrer" className="font-mono text-violet-700 dark:text-violet-300 hover:underline">{s.repoUrl}</a>
          : <span className="font-mono">{s.repoUrl}</span>)}
        {s.path && <span className="font-mono text-gray-600 dark:text-neutral-300"> {s.path}</span>}
        {s.chart && <span className="font-mono text-gray-600 dark:text-neutral-300"> chart {s.chart}</span>}
        {s.revision && <span className="text-gray-500 dark:text-neutral-400"> @ <span className="font-mono">{s.revision}</span></span>}
      </span>
    </Row>
  )
}

function Row({ label, children }: { label: string; children: ReactNode }) {
  return (
    <div className="flex gap-2">
      <dt className="w-16 shrink-0 text-gray-500 dark:text-neutral-400">{label}</dt>
      <dd className="min-w-0 text-gray-800 dark:text-neutral-200">{children}</dd>
    </div>
  )
}

function Chip({ tone, children }: { tone: 'on' | 'muted'; children: ReactNode }) {
  return (
    <span className={`rounded px-1.5 py-0.5 text-[10px] font-medium
                      ${tone === 'on'
                        ? 'bg-violet-100 text-violet-800 dark:bg-violet-500/20 dark:text-violet-200'
                        : 'bg-gray-100 text-gray-600 dark:bg-neutral-800 dark:text-neutral-400'}`}>
      {children}
    </span>
  )
}

function StatusText({ value }: { value: string }) {
  const good = value === 'Synced' || value === 'Ready'
  return (
    <span className={good ? 'text-emerald-700 dark:text-emerald-400' : 'text-amber-700 dark:text-amber-400'}>{value}</span>
  )
}

/**
 * For the Helm page: shown only when something other than Helm deploys the
 * release (Argo CD, Flux) — the case where a helm upgrade from here fights it.
 */
export function HelmReleaseManagementCard({ clusterId, namespace, release }: { clusterId: string; namespace: string; release: string }) {
  const { data } = useHelmReleaseManagement(clusterId, namespace, release)
  if (!data?.tool || data.tool === 'Helm') return null
  return <ManagementDetails m={data} />
}
