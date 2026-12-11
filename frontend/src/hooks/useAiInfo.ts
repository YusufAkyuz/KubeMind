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

/**
 * An admin can switch the provider while someone else has a page open, and this
 * is what tells that person their next request leaves the network. Hence the
 * polling: never more than a minute out of date.
 */
export function useAiInfo() {
  return useQuery<AiInfo>({
    queryKey: ['ai-info'],
    queryFn: async () => (await api.get<AiInfo>('/ai/info')).data,
    staleTime: 60_000,
    refetchInterval: 60_000,
    retry: false,
  })
}
