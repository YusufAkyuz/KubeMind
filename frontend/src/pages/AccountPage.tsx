import { useState, type FormEvent } from 'react'
import { useMutation, useQuery } from '@tanstack/react-query'
import { api, apiErrorMessage } from '../api/client'
import { SettingsLayout } from '../components/SettingsLayout'
import { PageHeader } from '../components/PageHeader'
import { ErrorBanner } from '../components/ErrorBanner'
import { useToast } from '../components/Toast'
import { useAuth } from '../auth/AuthContext'

interface Account {
  username: string
  role: string
  /** Where the password is kept, and so where it can be changed. */
  passwordSource: 'KUBEMIND' | 'CONFIGURATION' | 'SSO'
}

const MIN_PASSWORD = 8

export function AccountPage() {
  const { username } = useAuth()
  const { data, isLoading, isError, error } = useQuery<Account>({
    // Per user: the cache outlives a sign-out.
    queryKey: ['account', username],
    queryFn: async () => (await api.get<Account>('/account')).data,
  })

  return (
    <SettingsLayout>
      <PageHeader title="My account" subtitle={data && `Signed in as ${data.username}, role ${data.role}.`} />
      {isLoading && <p className="text-sm text-gray-400 dark:text-neutral-500">Loading…</p>}
      {isError && <ErrorBanner message={`Could not load your account: ${apiErrorMessage(error)}`} />}
      {data && (
        <section className="max-w-md rounded-lg border border-gray-200 dark:border-neutral-800 bg-white dark:bg-neutral-900 p-5">
          <h2 className="mb-4 text-sm font-semibold text-gray-700 dark:text-neutral-300">Password</h2>
          {data.passwordSource === 'SSO' && (
            <p className="text-sm text-gray-600 dark:text-neutral-400">
              You sign in through your identity provider, so there is no password here. Change it there.
            </p>
          )}
          {data.passwordSource === 'CONFIGURATION' && (
            <p className="text-sm text-gray-600 dark:text-neutral-400">
              This account&apos;s password is set on the server through <code>KUBEMIND_ADMIN_PASSWORD</code> (Helm:{' '}
              <code>auth.adminPassword</code>) and restored from there on every start. Change it there and restart
              the backend. For day-to-day work, use a personal account that an admin adds under Users.
            </p>
          )}
          {data.passwordSource === 'KUBEMIND' && <PasswordForm username={data.username} />}
        </section>
      )}
    </SettingsLayout>
  )
}

function PasswordForm({ username }: { username: string }) {
  const toast = useToast()
  const [current, setCurrent] = useState('')
  const [next, setNext] = useState('')
  const [repeat, setRepeat] = useState('')

  const change = useMutation({
    mutationFn: () => api.put('/account/password', { currentPassword: current, newPassword: next }),
    onSuccess: () => {
      toast.success('Password changed')
      setCurrent('')
      setNext('')
      setRepeat('')
    },
  })

  const mismatch = repeat !== '' && repeat !== next
  const submit = (e: FormEvent) => {
    e.preventDefault()
    change.mutate()
  }

  return (
    <form onSubmit={submit} className="space-y-4">
      {/* Tells a password manager which saved login to update. */}
      <input type="text" name="username" value={username} autoComplete="username" readOnly hidden />
      <PasswordField label="Current password" value={current} onChange={setCurrent} autoComplete="current-password" />
      <PasswordField label="New password" value={next} onChange={setNext} autoComplete="new-password"
        hint={`At least ${MIN_PASSWORD} characters.`} />
      <PasswordField label="Repeat new password" value={repeat} onChange={setRepeat} autoComplete="new-password" />
      <div aria-live="polite" className="text-sm text-red-600 dark:text-red-400 empty:hidden">
        {mismatch ? 'The new passwords don’t match.'
          : change.isError ? apiErrorMessage(change.error, 'Could not change the password') : null}
      </div>
      <p className="text-xs text-gray-400 dark:text-neutral-500">
        This signs you out of every other browser.
      </p>
      <div className="flex justify-end">
        <button
          type="submit"
          disabled={change.isPending || !current || next.length < MIN_PASSWORD || repeat !== next}
          className="rounded-md bg-blue-600 px-3.5 py-2 text-sm font-medium text-white
                     hover:bg-blue-700 disabled:opacity-50 transition-colors"
        >
          {change.isPending ? 'Saving…' : 'Change password'}
        </button>
      </div>
    </form>
  )
}

interface FieldProps {
  label: string
  value: string
  onChange: (value: string) => void
  autoComplete: string
  hint?: string
}

function PasswordField({ label, value, onChange, autoComplete, hint }: FieldProps) {
  return (
    <label className="block">
      <span className="block text-xs text-gray-500 dark:text-neutral-400 mb-1.5">{label}</span>
      <input
        type="password"
        value={value}
        onChange={(e) => onChange(e.target.value)}
        autoComplete={autoComplete}
        className="w-full rounded-md border border-gray-300 dark:border-neutral-600 bg-white dark:bg-neutral-800
                   text-gray-900 dark:text-neutral-100 px-3 py-2 text-sm
                   focus:outline-none focus:ring-2 focus:ring-blue-500 focus:border-transparent"
      />
      {hint && <span className="mt-1.5 block text-xs text-gray-400 dark:text-neutral-500">{hint}</span>}
    </label>
  )
}
