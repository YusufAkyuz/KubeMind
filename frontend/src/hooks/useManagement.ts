import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client'
import type { Management } from '../types/k8s'

/**
 * Who manages an object. Shared by the drawer card and every action dialog for
 * the same object through the query key, so they cost one request between them.
 */
export function useManagement(clusterId: string | undefined, ns: string | undefined, kind: string, name: string | undefined) {
  return useQuery<Management>({
    queryKey: ['management', clusterId, ns, kind, name],
    queryFn: async () =>
      (await api.get<Management>(`/clusters/${clusterId}/namespaces/${ns}/resources/${kind}/${name}/management`)).data,
    enabled: !!clusterId && !!ns && ns !== 'all' && !!name,
    staleTime: 30_000,
    retry: 1,
  })
}

/** Whether something other than Helm itself deploys a Helm release (Argo CD, Flux). */
export function useHelmReleaseManagement(clusterId: string | undefined, ns: string | undefined, release: string | undefined) {
  return useQuery<Management>({
    queryKey: ['helm-release-management', clusterId, ns, release],
    queryFn: async () =>
      (await api.get<Management>(`/clusters/${clusterId}/namespaces/${ns}/helm/releases/${release}/management`)).data,
    enabled: !!clusterId && !!ns && !!release,
    staleTime: 30_000,
    retry: 1,
  })
}
