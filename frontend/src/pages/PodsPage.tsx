import { useState } from 'react'
import { useParams, useNavigate } from 'react-router-dom'
import { useQuery, useQueryClient } from '@tanstack/react-query'
import { api, apiErrorMessage } from '../api/client'
import { useCanWrite } from '../auth/useCanWrite'
import { ConfirmDialog } from '../components/ConfirmDialog'
import { useToast } from '../components/Toast'
import { Layout } from '../components/Layout'
import { PageHeader } from '../components/PageHeader'
import { Table, Tr, Td, withNamespaceColumn } from '../components/Table'
import { StatusBadge } from '../components/StatusBadge'
import { DetailDrawer, DrawerRow, DrawerSection } from '../components/DetailDrawer'
import { ErrorBanner } from '../components/ErrorBanner'
import { useSSE } from '../hooks/useSSE'
import { useTerminalPanel } from '../terminal/TerminalPanelContext'
import { formatAge } from '../utils/format'
import { IconTerminal } from '../components/Icons'
import { ChangeEffectNotice } from '../components/ChangeEffectNotice'
import { ExplainPanel } from '../components/ExplainPanel'
import { ManagementCard } from '../components/ManagementCard'
import { CreateResourceButton } from '../components/CreateResourceButton'
import type { Pod, PodMetrics } from '../types/k8s'

const COLUMNS = [
  { key: 'name', label: 'Name' },
  { key: 'status', label: 'Status' },
  { key: 'ready', label: 'Ready' },
  { key: 'restarts', label: 'Restarts' },
  { key: 'cpu', label: 'CPU', className: 'hidden @2xl:table-cell' },
  { key: 'memory', label: 'Memory', className: 'hidden @2xl:table-cell' },
  { key: 'node', label: 'Node', className: 'hidden @2xl:table-cell' },
  { key: 'ip', label: 'IP', className: 'hidden @4xl:table-cell' },
  { key: 'age', label: 'Age' },
]

export function PodsPage() {
  const { clusterId, ns } = useParams<{ clusterId: string; ns: string }>()
  const navigate = useNavigate()
  const terminalPanel = useTerminalPanel()
  const canWrite = useCanWrite(clusterId)
  const toast = useToast()
  const queryClient = useQueryClient()
  const [selected, setSelected] = useState<Pod | null>(null)
  const [deleteOpen, setDeleteOpen] = useState(false)
  const queryKey = ['pods', clusterId, ns]

  const deletePod = async () => {
    if (!selected) return
    try {
      await api.delete(`/clusters/${clusterId}/namespaces/${selected.namespace}/pods/${selected.name}`)
      toast.success(`Pod ${selected.name} deleted`)
      setSelected(null)
      queryClient.invalidateQueries({ queryKey })
    } catch (e) {
      throw new Error(apiErrorMessage(e, 'Delete failed'))
    }
  }

  const noNamespace = ns === '_'
  const { data, isLoading, isError, error } = useQuery<Pod[]>({
    queryKey,
    queryFn: async () => (await api.get<Pod[]>(`/clusters/${clusterId}/namespaces/${ns}/pods`)).data,
    enabled: !!clusterId && !!ns && !noNamespace,
  })

  const streamError = useSSE<Pod[]>(clusterId && ns ? `/api/clusters/${clusterId}/watch/namespaces/${ns}/pods` : null, queryKey)

  // metrics-server is optional — an empty array (not an error) means it isn't installed.
  const { data: metrics } = useQuery<PodMetrics[]>({
    queryKey: ['pod-metrics', clusterId, ns],
    queryFn: async () => (await api.get<PodMetrics[]>(`/clusters/${clusterId}/namespaces/${ns}/metrics/pods`)).data,
    enabled: !!clusterId && !!ns && !noNamespace,
    refetchInterval: 15_000,
    retry: false,
  })
  const metricsByName = new Map((metrics ?? []).map((m) => [m.name, m]))
  const showNsColumn = ns === 'all'

  return (
    <Layout>
      <PageHeader
        title="Pods"
        subtitle={ns === 'all' ? 'All namespaces' : ns ? `namespace: ${ns}` : undefined}
        count={data?.length}
        noun="pod"
        actions={<CreateResourceButton clusterId={clusterId} ns={ns} kind="Pod" />}
      />

      {noNamespace && (
        <div className="rounded-xl border border-dashed border-gray-200 dark:border-neutral-700 bg-white dark:bg-neutral-900 px-6 py-12 text-center">
          <p className="text-sm text-gray-400 dark:text-neutral-500">Select a namespace from the sidebar to view pods.</p>
        </div>
      )}
      {isLoading && !isError && !streamError && <p className="text-sm text-gray-400 dark:text-neutral-500">Loading…</p>}
      {isError && <ErrorBanner message={`Could not load pods: ${apiErrorMessage(error)}`} />}
      {!isError && streamError && <ErrorBanner message={streamError} />}

      {data && (
        <Table columns={withNamespaceColumn(COLUMNS, showNsColumn)}>
          {data.map((pod) => {
            const readyCount = pod.containers.filter((c) => c.ready).length
            const isHealthy = (pod.phase === 'Running' && (pod.containers.length === 0 || readyCount === pod.containers.length)) ||
                              pod.phase === 'Succeeded' || pod.phase === 'Completed'
            return (
              <Tr
                key={`${pod.namespace}/${pod.name}`}
                onClick={() => setSelected(pod)}
                highlighted={selected?.name === pod.name && selected?.namespace === pod.namespace}
              >
                <Td className="font-medium text-gray-900 dark:text-neutral-100">{pod.name}</Td>
                {showNsColumn && <Td className="text-gray-500 dark:text-neutral-400">{pod.namespace}</Td>}
                <Td>
                  <div className="flex items-center gap-1.5">
                    <StatusBadge status={pod.phase} />
                    {!isHealthy && pod.lastTerminatedReason && pod.lastTerminatedReason !== pod.phase && (
                      <span className="inline-flex items-center rounded-md bg-red-500/15 px-2 py-0.5 text-xs font-semibold text-red-600 dark:text-red-400 border border-red-500/20">
                        {pod.lastTerminatedReason}
                      </span>
                    )}
                  </div>
                </Td>
                <Td className="tabular-nums text-gray-500 dark:text-neutral-400">{readyCount}/{pod.containers.length}</Td>
                <Td>
                  <span className={!isHealthy && pod.restartCount > 0 ? 'font-semibold text-red-600 dark:text-red-400' : 'text-gray-500 dark:text-neutral-400 tabular-nums'}>
                    {pod.restartCount}
                  </span>
                </Td>
                <Td className="hidden @2xl:table-cell text-gray-500 dark:text-neutral-400">{metricsByName.get(pod.name)?.cpuUsage ?? '—'}</Td>
                <Td className="hidden @2xl:table-cell text-gray-500 dark:text-neutral-400">{metricsByName.get(pod.name)?.memoryUsage ?? '—'}</Td>
                <Td className="hidden @2xl:table-cell text-gray-400 dark:text-neutral-500 text-xs">{pod.nodeName ?? '—'}</Td>
                <Td className="hidden @4xl:table-cell font-mono text-xs text-gray-400 dark:text-neutral-500">{pod.podIP ?? '—'}</Td>
                <Td className="text-gray-400 dark:text-neutral-500 tabular-nums">{formatAge(pod.creationTimestamp)}</Td>
              </Tr>
            )
          })}
        </Table>
      )}

      {(() => {
        const selectedReadyCount = selected?.containers.filter((c) => c.ready).length ?? 0
        const isSelectedHealthy = selected
          ? (selected.phase === 'Running' && (selected.containers.length === 0 || selectedReadyCount === selected.containers.length)) ||
            selected.phase === 'Succeeded' || selected.phase === 'Completed'
          : true

        return (
          <DetailDrawer
            open={!!selected}
            title={selected?.name ?? ''}
            subtitle={`Pod · ${selected?.namespace ?? ns}`}
            onClose={() => setSelected(null)}
          >
            {selected && ns && (
              <>
                <div className="pb-3">
                  <ChangeEffectNotice
                clusterId={clusterId!}
                resourceRef={`Pod/${selected.namespace}/${selected.name}`}
              />
              <ManagementCard clusterId={clusterId!} namespace={selected.namespace} kind="Pod" name={selected.name} />
              <ExplainPanel
                    key={`${clusterId}/${selected.namespace}/${selected.name}`}
                    clusterId={clusterId!}
                    namespace={selected.namespace}
                    kind="Pod"
                    name={selected.name}
                  />
                </div>

                <DrawerSection title="Overview" />
                <DrawerRow label="Status" value={
                  <div className="flex items-center gap-2">
                    <StatusBadge status={selected.phase} />
                  </div>
                } />
                {!isSelectedHealthy && selected.lastTerminatedReason && selected.lastTerminatedReason !== selected.phase && (
                  <DrawerRow label="Reason" value={<span className="font-semibold text-red-600 dark:text-red-400">{selected.lastTerminatedReason}</span>} />
                )}
                <DrawerRow label="Namespace" value={selected.namespace} />
                <DrawerRow label="Node" value={selected.nodeName} />
                <DrawerRow label="Pod IP" value={<span className="font-mono text-xs">{selected.podIP}</span>} />
                <DrawerRow label="Restarts" value={
                  <span className={!isSelectedHealthy && selected.restartCount > 0 ? 'font-semibold text-red-600 dark:text-red-400' : ''}>{selected.restartCount}</span>
                } />
                <DrawerRow label="CPU (usage)" value={metricsByName.get(selected.name)?.cpuUsage ?? '—'} />
                <DrawerRow label="Memory (usage)" value={metricsByName.get(selected.name)?.memoryUsage ?? '—'} />
                <DrawerRow label="Age" value={formatAge(selected.creationTimestamp)} />

                {canWrite && (
                  <>
                    <DrawerSection title="Actions" />
                    <button
                      onClick={() => setDeleteOpen(true)}
                      className="rounded-md border border-red-200 dark:border-red-500/30 px-3 py-1.5 text-xs font-medium
                                 text-red-600 dark:text-red-400 hover:bg-red-50 dark:hover:bg-red-500/10 transition-colors"
                    >
                      Delete pod
                    </button>
                  </>
                )}

                {selected.containers.length > 0 && (
                  <>
                    <DrawerSection title="Containers" />
                    {selected.containers.map((c) => (
                      <div key={c.name} className="rounded-lg border border-gray-200 dark:border-neutral-700 p-3 space-y-1.5">
                        <div className="flex items-center justify-between gap-2">
                          <span className="text-sm font-medium text-gray-900 dark:text-neutral-100 truncate">{c.name}</span>
                          <div className="flex items-center gap-2 shrink-0">
                            <StatusBadge status={c.ready ? 'Ready' : 'NotReady'} />
                            <button
                              onClick={(e) => {
                                e.stopPropagation()
                                navigate(`/clusters/${clusterId}/namespaces/${selected.namespace}/pods/${selected.name}/logs?container=${c.name}`)
                              }}
                              className="flex items-center gap-1 text-xs text-blue-600 dark:text-blue-400 hover:text-blue-800 transition-colors"
                              title="View logs"
                            >
                              <IconTerminal className="w-3.5 h-3.5" />
                              Logs
                            </button>
                            {/* Not ADMIN-gated: exec uses the target cluster's own
                                kubeconfig — real Kubernetes RBAC decides what it
                                can actually do, same as any other cluster action. */}
                            <button
                              onClick={(e) => {
                                e.stopPropagation()
                                terminalPanel.openPodExec(
                                  clusterId!, selected.namespace, selected.name,
                                  selected.containers.map((sc) => sc.name), c.name,
                                )
                              }}
                              className="flex items-center gap-1 text-xs text-blue-600 dark:text-blue-400 hover:text-blue-800 transition-colors"
                              title="Open terminal"
                            >
                              <IconTerminal className="w-3.5 h-3.5" />
                              Exec
                            </button>
                          </div>
                        </div>
                        <p className="font-mono text-xs text-gray-400 dark:text-neutral-500 break-all">{c.image}</p>
                        <div className="flex items-center gap-4 text-xs">
                          <span className={!isSelectedHealthy && c.restartCount > 0 ? 'font-semibold text-red-600 dark:text-red-400' : 'text-gray-400 dark:text-neutral-500'}>
                            Restarts: {c.restartCount}
                          </span>
                          {!isSelectedHealthy && c.lastTerminatedReason && c.lastTerminatedReason !== selected.lastTerminatedReason && (
                            <span className="inline-flex items-center rounded bg-red-500/15 px-1.5 py-0.5 font-semibold text-red-600 dark:text-red-400 border border-red-500/20">
                              Reason: {c.lastTerminatedReason}
                            </span>
                          )}
                        </div>
                      </div>
                    ))}
                  </>
                )}
              </>
            )}
          </DetailDrawer>
        )
      })()}

      <ConfirmDialog
        open={deleteOpen}
        title={`Delete pod ${selected?.name ?? ''}`}
        message={
          <>
            The pod will be terminated. If it is managed by a Deployment/ReplicaSet a replacement
            will be created automatically; a standalone pod is <span className="font-medium">gone for good</span>.
          </>
        }
        confirmLabel="Delete"
        danger
        requireText={selected?.name}
        onConfirm={deletePod}
        onClose={() => setDeleteOpen(false)}
      />
    </Layout>
  )
}
