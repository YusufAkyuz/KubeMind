import { useId, useState, type ReactNode } from 'react'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { api, apiErrorMessage } from '../api/client'
import { SettingsLayout } from '../components/SettingsLayout'
import { PageHeader } from '../components/PageHeader'
import { ErrorBanner } from '../components/ErrorBanner'
import { useToast } from '../components/Toast'
import { formatAge } from '../utils/format'

type Provider = 'ollama' | 'openai' | 'anthropic'

interface AiSettings {
  /** false while KUBEMIND_AI_PROVIDER decides on the server. */
  editable: boolean
  canStoreKey: boolean
  provider: Provider
  /** Blank means the provider's default, as does a blank baseUrl. */
  model: string
  baseUrl: string
  /** The key itself is never sent back. */
  apiKeySet: boolean
  /** null: automatic */
  backgroundSummaries: boolean | null
  backgroundSummariesEditable: boolean
  ollamaModel: string
  ollamaBaseUrl: string
  updatedBy: string | null
  updatedAt: string | null
}

interface TestResult { ok: boolean; message: string }

const SETTINGS_KEY = ['ai-settings']

const HOSTED: Record<Exclude<Provider, 'ollama'>, { label: string; baseUrl: string }> = {
  openai: { label: 'OpenAI', baseUrl: 'https://api.openai.com' },
  anthropic: { label: 'Anthropic', baseUrl: 'https://api.anthropic.com' },
}

const INPUT = `w-full rounded-md border border-gray-300 dark:border-neutral-600 bg-white dark:bg-neutral-800
  text-gray-900 dark:text-neutral-100 placeholder:text-gray-400 dark:placeholder:text-neutral-500 px-3 py-2 text-sm
  focus:outline-none focus:ring-2 focus:ring-blue-500 focus:border-transparent disabled:opacity-60`

export function AiSettingsPage() {
  const { data, isLoading, isError, error } = useQuery<AiSettings>({
    queryKey: SETTINGS_KEY,
    queryFn: async () => (await api.get<AiSettings>('/settings/ai')).data,
    // A background refetch must not replace what is being typed.
    refetchOnWindowFocus: false,
  })

  return (
    <SettingsLayout>
      <PageHeader
        title="AI settings"
        subtitle="Which model answers Explain, chat and the YAML helpers, for everyone using this KubeMind."
      />
      {isLoading && <p className="text-sm text-gray-400 dark:text-neutral-500">Loading…</p>}
      {isError && <ErrorBanner message={`Could not load the AI settings: ${apiErrorMessage(error)}`} />}
      {/* Keyed so that saving starts the form over from what the server stored, with the key field empty. */}
      {data && <AiSettingsForm key={data.updatedAt ?? 'default'} settings={data} />}
    </SettingsLayout>
  )
}

function AiSettingsForm({ settings }: { settings: AiSettings }) {
  const toast = useToast()
  const queryClient = useQueryClient()
  const [provider, setProvider] = useState<Provider>(settings.provider)
  const [model, setModel] = useState(settings.model)
  const [baseUrl, setBaseUrl] = useState(settings.baseUrl)
  const [apiKey, setApiKey] = useState('')
  const [summaries, setSummaries] = useState(String(settings.backgroundSummaries ?? 'auto'))

  const hosted = provider === 'ollama' ? null : HOSTED[provider]
  const address = (p: Provider, url: string) =>
    url.trim().replace(/\/+$/, '') || (p === 'ollama' ? settings.ollamaBaseUrl : HOSTED[p].baseUrl)
  // The server enforces this; here it only decides what to tell the admin.
  const keyStillApplies = settings.apiKeySet && provider === settings.provider
    && address(provider, baseUrl) === address(settings.provider, settings.baseUrl)
  const keyOptional = provider === 'openai' && address(provider, baseUrl) !== HOSTED.openai.baseUrl

  const draft = () => ({
    provider, model, baseUrl,
    apiKey: hosted ? apiKey : '',
    backgroundSummaries: summaries === 'auto' ? null : summaries === 'true',
  })

  const test = useMutation({
    mutationFn: async () => (await api.post<TestResult>('/settings/ai/test', draft())).data,
  })
  const save = useMutation({
    mutationFn: async () => (await api.put<AiSettings>('/settings/ai', draft())).data,
    onSuccess: (saved) => {
      toast.success('AI settings saved. They apply from the next request.')
      queryClient.setQueryData(SETTINGS_KEY, saved)
      // The notice next to every AI button names the provider.
      queryClient.invalidateQueries({ queryKey: ['ai-info'] })
    },
  })

  /** A result describes the values it was run with, so any edit retires it. */
  const edit = <T,>(set: (value: T) => void) => (value: T) => { set(value); test.reset(); save.reset() }

  const changeProvider = edit((next: Provider) => {
    setProvider(next)
    // Another provider's model, address and key mean nothing here.
    const back = next === settings.provider
    setModel(back ? settings.model : '')
    setBaseUrl(back ? settings.baseUrl : '')
    setApiKey('')
  })

  const busy = test.isPending || save.isPending
  const locked = !settings.editable
  const ready = provider === 'ollama' || (model.trim() && (apiKey.trim() || keyStillApplies || keyOptional))
  const failure = save.error ?? test.error

  return (
    <form
      className="max-w-2xl space-y-5 rounded-lg border border-gray-200 dark:border-neutral-800 bg-white dark:bg-neutral-900 p-5"
      onSubmit={(e) => { e.preventDefault(); test.reset(); save.mutate() }}
    >
      {locked && (
        <p className="rounded-md bg-gray-50 dark:bg-neutral-800/60 px-3 py-2 text-sm text-gray-600 dark:text-neutral-300">
          Set on the server through the <code>KUBEMIND_AI_*</code> variables (Helm: <code>ai.*</code>), so it
          can&apos;t be changed here. Remove <code>KUBEMIND_AI_PROVIDER</code> to manage it on this page.
        </p>
      )}

      <Field label="Provider">
        {(id) => (
          <select id={id} value={provider} disabled={locked || busy} className={INPUT}
            onChange={(e) => changeProvider(e.target.value as Provider)}>
            <option value="ollama">Ollama (your own server)</option>
            <option value="anthropic">Anthropic</option>
            <option value="openai">OpenAI, or any compatible server</option>
          </select>
        )}
      </Field>

      {hosted && (
        <p className="text-sm text-amber-700 dark:text-amber-400">
          Resource specs, events, logs and chat messages from every user go to this provider. Credentials
          KubeMind recognises are removed first; names, images and log text are not. Check that this is allowed
          for your data.
        </p>
      )}

      <Field label="Model" hint={locked ? undefined : hosted
        ? 'The exact model id from the provider. It decides what each request costs.'
        : 'Leave empty for the server default. The model must already be pulled.'}>
        {(id) => (
          <input id={id} value={model} disabled={locked || busy} maxLength={128} autoComplete="off" spellCheck={false}
            placeholder={hosted ? '' : settings.ollamaModel} className={INPUT}
            onChange={(e) => edit(setModel)(e.target.value)} />
        )}
      </Field>

      <Field label="Address" hint={locked ? undefined : provider === 'openai'
        ? 'Leave empty for OpenAI itself. For vLLM, LiteLLM, OpenRouter and similar, the base URL from their docs.'
        : 'Leave empty for the default.'}>
        {(id) => (
          <input id={id} value={baseUrl} disabled={locked || busy} maxLength={512} autoComplete="off" spellCheck={false}
            placeholder={hosted ? hosted.baseUrl : settings.ollamaBaseUrl} className={INPUT}
            onChange={(e) => edit(setBaseUrl)(e.target.value)} />
        )}
      </Field>

      {hosted && (
        <Field label="API key" hint={keyHint()}>
          {(id) => (
            <input id={id} type="password" value={apiKey} disabled={locked || busy || !settings.canStoreKey}
              maxLength={1024} autoComplete="new-password" className={INPUT}
              placeholder={keyStillApplies ? 'Saved. Leave empty to keep it' : ''}
              onChange={(e) => edit(setApiKey)(e.target.value)} />
          )}
        </Field>
      )}

      <Field label="Background summaries" hint={settings.backgroundSummariesEditable
        ? 'Every 15 minutes KubeMind can summarise recurring warnings without anyone asking. Automatic does this only while the model is on your private network.'
        : locked ? undefined : 'Set on the server through KUBEMIND_AI_BACKGROUND_SUMMARIES.'}>
        {(id) => (
          <select id={id} value={summaries} disabled={!settings.backgroundSummariesEditable || busy} className={INPUT}
            onChange={(e) => edit(setSummaries)(e.target.value)}>
            <option value="auto">Automatic</option>
            <option value="true">On</option>
            <option value="false">Off</option>
          </select>
        )}
      </Field>

      {!locked && (
        <>
          <div aria-live="polite" className="text-sm empty:hidden">
            {test.data && !failure && (
              <p className={test.data.ok ? 'text-emerald-700 dark:text-emerald-400' : 'text-red-600 dark:text-red-400'}>
                {test.data.message}
              </p>
            )}
            {failure && (
              <p className="text-red-600 dark:text-red-400">{apiErrorMessage(failure, 'The request failed')}</p>
            )}
          </div>
          <div className="flex flex-wrap items-center justify-end gap-2 border-t border-gray-100 dark:border-neutral-800 pt-4">
            {settings.updatedBy && settings.updatedAt && (
              <span className="mr-auto text-xs text-gray-400 dark:text-neutral-500">
                Last saved by {settings.updatedBy}, {formatAge(settings.updatedAt)} ago
              </span>
            )}
            <button
              type="button"
              onClick={() => { save.reset(); test.mutate() }}
              disabled={busy || !ready}
              title="Sends one short message with the values above, without saving them"
              className="rounded-md border border-gray-300 dark:border-neutral-600 px-3.5 py-2 text-sm text-gray-700 dark:text-neutral-300
                         hover:bg-gray-50 dark:hover:bg-neutral-800 disabled:opacity-50 transition-colors"
            >
              {test.isPending ? 'Testing…' : 'Test connection'}
            </button>
            <button
              type="submit"
              disabled={busy || !ready}
              className="rounded-md bg-blue-600 px-3.5 py-2 text-sm font-medium text-white
                         hover:bg-blue-700 disabled:opacity-50 transition-colors"
            >
              {save.isPending ? 'Saving…' : 'Save'}
            </button>
          </div>
        </>
      )}
    </form>
  )

  function keyHint() {
    if (locked) return settings.apiKeySet ? 'Set on the server.' : 'None set.'
    if (!settings.canStoreKey) {
      return 'A key can\'t be stored until KUBEMIND_ENCRYPTION_KEY is set on the server. Servers that need no key still work.'
    }
    if (settings.apiKeySet && !keyStillApplies) {
      return 'The saved key belongs to a different provider or address and won\'t be sent here. Saving replaces it'
        + (keyOptional ? '; leave empty if this server needs none.' : '.')
    }
    return 'Stored encrypted and never shown again.' + (keyOptional ? ' Leave empty if this server needs none.' : '')
  }
}

function Field({ label, hint, children }: { label: string; hint?: string; children: (id: string) => ReactNode }) {
  const id = useId()
  return (
    <div>
      <label htmlFor={id} className="block text-xs text-gray-500 dark:text-neutral-400 mb-1.5">{label}</label>
      {children(id)}
      {hint && <p className="mt-1.5 text-xs text-gray-400 dark:text-neutral-500">{hint}</p>}
    </div>
  )
}
