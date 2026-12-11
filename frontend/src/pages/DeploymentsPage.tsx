import { useState } from 'react'
import { useParams } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { api, apiErrorMessage } from '../api/client'
import { Layout } from '../components/Layout'
import { PageHeader } from '../components/PageHeader'
import { Table, Tr, Td, withNamespaceColumn } from '../components/Table'
import { StatusBadge } from '../components/StatusBadge'
import { DetailDrawer, DrawerRow, DrawerSection } from '../components/DetailDrawer'
import { ErrorBanner } from '../components/ErrorBanner'
import { useSSE } from '../hooks/useSSE'
import { formatAge } from '../utils/format'
import { useCanWrite } from '../auth/useCanWrite'
import { DeploymentActions } from '../components/DeploymentActions'
import { CreateResourceButton } from '../components/CreateResourceButton'
import { ChangeEffectNotice } from '../components/ChangeEffectNotice'
import { ExplainPanel } from '../components/ExplainPanel'
import { ManagementCard } from '../components/ManagementCard'
import { ManagedByBadge } from '../components/ManagedByBadge'
import type { Deployment } from '../types/k8s'

const COLUMNS = [
  { key: 'name', label: 'Name' },
  { key: 'status', label: 'Status' },
  { key: 'ready', label: 'Ready' },
  { key: 'strategy', label: 'Strategy', className: 'hidden @[600px]:table-cell' },
  { key: 'image', label: 'Image', className: 'hidden @2xl:table-cell' },
  { key: 'age', label: 'Age' },
]

function replicaStatus(d: Deployment): string {
  if (d.desiredReplicas === 0) return 'Unknown'
  if (d.readyReplicas === d.desiredReplicas) return 'Ready'
  if (d.readyReplicas === 0) return 'Failed'
  return 'Pending'
}

export function DeploymentsPage() {
  const { clusterId, ns } = useParams<{ clusterId: string; ns: string }>()
  const canWrite = useCanWrite(clusterId)
  const [selected, setSelected] = useState<Deployment | null>(null)
  const queryKey = ['deployments', clusterId, ns]

  const noNamespace = ns === '_'
  const { data, isLoading, isError, error } = useQuery<Deployment[]>({
    queryKey,
    queryFn: async () => (await api.get<Deployment[]>(`/clusters/${clusterId}/namespaces/${ns}/deployments`)).data,
    enabled: !!clusterId && !!ns && !noNamespace,
  })

  const streamError = useSSE<Deployment[]>(clusterId && ns ? `/api/clusters/${clusterId}/watch/namespaces/${ns}/deployments` : null, queryKey)

  const showNsColumn = ns === 'all'

  return (
    <Layout>
      <PageHeader
        title="Deployments"
        subtitle={ns === 'all' ? 'All namespaces' : ns ? `namespace: ${ns}` : undefined}
        count={data?.length}
        noun="deployment"
        actions={<CreateResourceButton clusterId={clusterId} ns={ns} kind="Deployment" />}
      />

      {noNamespace && (
        <div className="rounded-xl border border-dashed border-gray-200 dark:border-neutral-700 bg-white dark:bg-neutral-900 px-6 py-12 text-center">
          <p className="text-sm text-gray-400 dark:text-neutral-500">Select a namespace from the sidebar to view deployments.</p>
        </div>
      )}
      {isLoading && !isError && !streamError && <p className="text-sm text-gray-400 dark:text-neutral-500">Loading…</p>}
      {isError && <ErrorBanner message={`Could not load deployments: ${apiErrorMessage(error)}`} />}
      {!isError && streamError && <ErrorBanner message={streamError} />}

      {data && (
        <Table columns={withNamespaceColumn(COLUMNS, showNsColumn)}>
          {data.map((d) => (
            <Tr
              key={`${d.namespace}/${d.name}`}
              onClick={() => setSelected(d)}
              highlighted={selected?.name === d.name && selected?.namespace === d.namespace}
            >
              <Td className="font-medium text-gray-900 dark:text-neutral-100">{d.name}<ManagedByBadge managedBy={d.managedBy} /></Td>
              {showNsColumn && <Td className="text-gray-500 dark:text-neutral-400">{d.namespace}</Td>}
              <Td><StatusBadge status={replicaStatus(d)} /></Td>
              <Td className="tabular-nums text-gray-500 dark:text-neutral-400">{d.readyReplicas}/{d.desiredReplicas}</Td>
              <Td className="hidden @[600px]:table-cell text-xs text-gray-400 dark:text-neutral-500">{d.strategy}</Td>
              <Td className="hidden @2xl:table-cell font-mono text-xs text-gray-400 dark:text-neutral-500 max-w-[240px] truncate">
                {d.image ?? '—'}
              </Td>
              <Td className="text-gray-400 dark:text-neutral-500 tabular-nums">{formatAge(d.creationTimestamp)}</Td>
            </Tr>
          ))}
        </Table>
      )}

      <DetailDrawer
        open={!!selected}
        title={selected?.name ?? ''}
        subtitle={`Deployment · ${selected?.namespace ?? ns}`}
        onClose={() => setSelected(null)}
      >
        {selected && ns && (
          <>
            <div className="pb-3">
              <ChangeEffectNotice
                clusterId={clusterId!}
                resourceRef={`Deployment/${selected.namespace}/${selected.name}`}
              />
              <ManagementCard clusterId={clusterId!} namespace={selected.namespace} kind="Deployment" name={selected.name} />
              <ExplainPanel
                key={`${clusterId}/${selected.namespace}/${selected.name}`}
                clusterId={clusterId!}
                namespace={selected.namespace}
                kind="Deployment"
                name={selected.name}
              />
            </div>

            {canWrite && (
              <div className="pb-3">
                <DeploymentActions
                  key={`${clusterId}/${selected.namespace}/${selected.name}`}
                  clusterId={clusterId!}
                  namespace={selected.namespace}
                  deployment={selected}
                  onActionDone={() => setSelected(null)}
                />
              </div>
            )}

            <DrawerSection title="Overview" />
            <DrawerRow label="Status" value={<StatusBadge status={replicaStatus(selected)} />} />
            <DrawerRow label="Namespace" value={selected.namespace} />
            <DrawerRow label="Strategy" value={selected.strategy} />
            <DrawerRow label="Age" value={formatAge(selected.creationTimestamp)} />

            <DrawerSection title="Replicas" />
            <DrawerRow label="Desired" value={selected.desiredReplicas} />
            <DrawerRow label="Ready" value={selected.readyReplicas} />
            <DrawerRow label="Available" value={selected.availableReplicas} />

            <DrawerSection title="Image" />
            <DrawerRow label="Container 0" value={
              <span className="font-mono text-xs break-all">{selected.image ?? '—'}</span>
            } />
          </>
        )}
      </DetailDrawer>
    </Layout>
  )
}
