import { useState } from 'react'
import { useQueryClient } from '@tanstack/react-query'
import { apiErrorMessage } from '../api/client'
import { Layout } from '../components/Layout'
import { PageHeader } from '../components/PageHeader'
import { Table, Tr, Td, withNamespaceColumn } from '../components/Table'
import { StatusBadge } from '../components/StatusBadge'
import { DetailDrawer, DrawerRow, DrawerSection } from '../components/DetailDrawer'
import { ErrorBanner, EmptyState } from '../components/ErrorBanner'
import { useNamespacedList, noNamespaceMessage } from '../hooks/useNamespacedList'
import { CreateResourceButton } from '../components/CreateResourceButton'
import { EditYamlButton } from '../components/EditYamlButton'
import { DeleteResourceButton } from '../components/DeleteResourceButton'
import { ExplainPanel } from '../components/ExplainPanel'
import { ManagementCard } from '../components/ManagementCard'
import { useCanWrite } from '../auth/useCanWrite'
import { formatAge } from '../utils/format'
import type { Pvc } from '../types/k8s'

const COLUMNS = [
  { key: 'name', label: 'Name' },
  { key: 'status', label: 'Status' },
  { key: 'capacity', label: 'Capacity' },
  { key: 'storageClass', label: 'Storage class', className: 'hidden @[600px]:table-cell' },
  { key: 'age', label: 'Age' },
]

// PVC phase → StatusBadge vocabulary (Bound is the healthy state).
const PHASE: Record<string, string> = { Bound: 'Ready', Pending: 'Pending', Lost: 'Failed' }

export function PvcsPage() {
  const { clusterId, ns, noNamespace, data, isLoading, isError, error } =
    useNamespacedList<Pvc>('persistentvolumeclaims')
  const canWrite = useCanWrite(clusterId)
  const [selected, setSelected] = useState<Pvc | null>(null)
  const queryClient = useQueryClient()
  const showNsColumn = ns === 'all'

  return (
    <Layout>
      <PageHeader title="Persistent Volume Claims"
                  subtitle={ns === 'all' ? 'All namespaces' : ns && ns !== '_' ? `namespace: ${ns}` : undefined}
                  count={data?.length} noun="claim"
                  actions={<CreateResourceButton clusterId={clusterId} ns={ns} kind="PersistentVolumeClaim" />} />

      {noNamespace && <EmptyState message={noNamespaceMessage('persistent volume claims')} />}
      {isLoading && <p className="text-sm text-gray-400 dark:text-neutral-500">Loading…</p>}
      {isError && <ErrorBanner message={`Could not load claims: ${apiErrorMessage(error)}`} />}

      {data && (
        <Table columns={withNamespaceColumn(COLUMNS, showNsColumn)}>
          {data.map((pvc) => (
            <Tr key={`${pvc.namespace}/${pvc.name}`} onClick={() => setSelected(pvc)}
                highlighted={selected?.name === pvc.name && selected?.namespace === pvc.namespace}>
              <Td className="font-medium text-gray-900 dark:text-neutral-100">{pvc.name}</Td>
              {showNsColumn && <Td className="text-gray-500 dark:text-neutral-400">{pvc.namespace}</Td>}
              <Td><StatusBadge status={PHASE[pvc.status] ?? 'Unknown'} /></Td>
              <Td className="text-gray-600 dark:text-neutral-400 tabular-nums">{pvc.capacity ?? '—'}</Td>
              <Td className="hidden @[600px]:table-cell text-gray-500 dark:text-neutral-400">{pvc.storageClass ?? '—'}</Td>
              <Td className="text-gray-400 dark:text-neutral-500 tabular-nums">{formatAge(pvc.creationTimestamp)}</Td>
            </Tr>
          ))}
        </Table>
      )}

      <DetailDrawer open={!!selected} title={selected?.name ?? ''} subtitle={`PVC · ${selected?.namespace ?? ns}`}
                    onClose={() => setSelected(null)}>
        {selected && ns && (
          <>
            <div className="pb-3">
              <ManagementCard clusterId={clusterId!} namespace={selected.namespace} kind="PersistentVolumeClaim" name={selected.name} />
              <ExplainPanel
                key={`${clusterId}/${selected.namespace}/${selected.name}`}
                clusterId={clusterId!}
                namespace={selected.namespace}
                kind="PersistentVolumeClaim"
                name={selected.name}
              />
            </div>

            {canWrite && (
              <div className="pb-3 flex flex-wrap gap-2">
                <EditYamlButton clusterId={clusterId!} ns={selected.namespace} kind="PersistentVolumeClaim" name={selected.name} />
                <DeleteResourceButton
                  clusterId={clusterId!} ns={selected.namespace} kind="PersistentVolumeClaim" name={selected.name}
                  onDeleted={() => { setSelected(null); queryClient.invalidateQueries({ queryKey: ['persistentvolumeclaims', clusterId, ns] }) }}
                />
              </div>
            )}

            <DrawerSection title="Overview" />
            <DrawerRow label="Status" value={<StatusBadge status={PHASE[selected.status] ?? 'Unknown'} />} />
            <DrawerRow label="Namespace" value={selected.namespace} />
            <DrawerRow label="Capacity" value={selected.capacity} />
            <DrawerRow label="Storage class" value={selected.storageClass} />
            <DrawerRow label="Access modes" value={selected.accessModes.join(', ') || '—'} />
            <DrawerRow label="Volume" value={<span className="font-mono text-xs break-all">{selected.volumeName ?? '—'}</span>} />
            <DrawerRow label="Age" value={formatAge(selected.creationTimestamp)} />
          </>
        )}
      </DetailDrawer>
    </Layout>
  )
}
