import { useAiInfo } from '../hooks/useAiInfo'

const TONE = 'text-gray-400 dark:text-neutral-500'

/** Goes with anything a model wrote. */
export function AiDisclaimer({ className = 'text-xs' }: { className?: string }) {
  return <p className={`${TONE} ${className}`}>AI-generated — verify before acting.</p>
}

interface DataNoticeProps {
  /** The surface has a free-text box. What people type there is not redacted, so say so. */
  typed?: boolean
  className?: string
}

/**
 * Says that using this surface sends data out, and to whom. Belongs where it is
 * read before the request is made, not next to the answer. Renders nothing when
 * the model is local — a notice that is always there stops being read.
 */
export function AiDataNotice({ typed = false, className = 'text-xs' }: DataNoticeProps) {
  const { data, isError } = useAiInfo()

  if (isError) {
    // Silence would read as "stays local", which is exactly what we don't know.
    return <p className={`${TONE} ${className}`}>Couldn&apos;t check where AI requests are sent.</p>
  }
  if (!data?.external) return null

  const destination = data.provider === data.host ? data.host : `${data.provider} (${data.host})`
  return (
    <p className={`text-amber-700 dark:text-amber-400 ${className}`}>
      AI requests go to {destination}. Credentials found in cluster data are removed first
      {typed ? '; what you write to the AI is sent as is.' : '.'}
    </p>
  )
}
