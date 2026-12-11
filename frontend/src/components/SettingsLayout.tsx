import type { ReactNode } from 'react'
import { NavLink } from 'react-router-dom'
import { Layout } from './Layout'
import { useAuth } from '../auth/AuthContext'

const TABS = [
  { to: '/settings/clusters', label: 'Clusters' },
  { to: '/settings/users', label: 'Users', adminOnly: true },
  { to: '/settings/ai', label: 'AI', adminOnly: true },
  { to: '/settings/account', label: 'My account' },
]

/** The page frame for everything that configures KubeMind itself rather than a cluster. */
export function SettingsLayout({ children }: { children: ReactNode }) {
  const { isAdmin } = useAuth()

  return (
    <Layout>
      <nav aria-label="Settings" className="mb-6 flex gap-1 overflow-x-auto border-b border-gray-200 dark:border-neutral-800">
        {TABS.filter((t) => isAdmin || !t.adminOnly).map((t) => (
          <NavLink
            key={t.to}
            to={t.to}
            className={({ isActive }) =>
              `shrink-0 border-b-2 px-3 py-2 text-sm transition-colors ${isActive
                ? 'border-blue-600 font-medium text-blue-600 dark:border-blue-400 dark:text-blue-400'
                : 'border-transparent text-gray-500 hover:text-gray-800 dark:text-neutral-400 dark:hover:text-neutral-200'}`}
          >
            {t.label}
          </NavLink>
        ))}
      </nav>
      {children}
    </Layout>
  )
}
