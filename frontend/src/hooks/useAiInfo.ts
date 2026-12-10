import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client'

export interface AiInfo {
  /** A name to show: "Anthropic", or the host of a custom OpenAI-compatible server. */
  provider: string
  model: string
  host: string
  /** true when requests leave the machine or private network KubeMind runs in. */
  external: boolean
}

/** Fixed for the lifetime of the deployment, like useAppConfig, but needs a login. */
export function useAiInfo() {
  return useQuery<AiInfo>({
    queryKey: ['ai-info'],
    queryFn: async () => (await api.get<AiInfo>('/ai/info')).data,
    staleTime: Infinity,
    gcTime: Infinity,
    retry: false,
  })
}
