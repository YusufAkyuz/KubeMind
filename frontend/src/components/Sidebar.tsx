import { useEffect, useRef, useState } from 'react'
import { Link, NavLink, useLocation, useNavigate } from 'react-router-dom'
import { useQuery } from '@tanstack/react-query'
import { api } from '../api/client'
import { useAuth } from '../auth/AuthContext'
import { usePrivilegedFeatures } from '../hooks/useAppConfig'
import { useTerminalPermission } from '../hooks/useClusterPermissions'
import type { ComponentType } from 'react'
import {
  IconServer,
  IconSettings,
  IconFolder,
  IconCube,
  IconClipboard,
  IconSliders,
  IconNetwork,
  IconDatabase,
  IconChevronDown,
  IconPlus,
  IconTerminal,
  IconLayers,
  IconShield,
  IconHelm,
  Logo, IconSun, IconMoon } from './Icons'
import { useTerminalPanel } from '../terminal/TerminalPanelContext'
import { useTheme } from '../theme/useTheme'
import type { Cluster, Namespace, Pod, PendingCluster } from '../types/k8s'

type IconType = ComponentType<{ className?: string }>

interface NavGroup {
  key: string
  label: string
  Icon: IconType
  items: { suffix: string; label: string; clusterScoped?: boolean }[]
}

// Namespaced resource groups, collapsible per category. Cluster-wide items handled separately.
const GROUPS: NavGroup[] = [
  {
    key: 'workloads', label: 'Workloads', Icon: IconCube, items: [
      { suffix: 'pods', label: 'Pods' },
      { suffix: 'deployments', label: 'Deployments' },
      { suffix: 'statefulsets', label: 'StatefulSets' },
      { suffix: 'daemonsets', label: 'DaemonSets' },
      { suffix: 'jobs', label: 'Jobs' },
      { suffix: 'cronjobs', label: 'CronJobs' },
      { suffix: 'hpas', label: 'HPAs' },
      { suffix: 'events', label: 'Events' },
    ],
  },
  {
    key: 'config', label: 'Config', Icon: IconSliders, items: [
      { suffix: 'configmaps', label: 'ConfigMaps' },
      { suffix: 'secrets', label: 'Secrets' },
    ],
  },
  {
    key: 'network', label: 'Network', Icon: IconNetwork, items: [
      { suffix: 'services', label: 'Services' },
      { suffix: 'ingresses', label: 'Ingresses' },
    ],
  },
  {
    key: 'storage', label: 'Storage', Icon: IconDatabase, items: [
      { suffix: 'persistentvolumeclaims', label: 'Persistent Volume Claims' },
      // Cluster-scoped (no namespace segment) — sits in the same group as PVCs.
      { suffix: 'persistentvolumes', label: 'Persistent Volumes', clusterScoped: true },
    ],
  },
  {
    // Create/Edit/(Delete for the namespaced ones) are wired up for every kind
    // here — see ResourceCreationService's class comment for the privilege-
    // escalation trade-off the maintainer explicitly accepted (2026-07).
    key: 'access', label: 'Access Control', Icon: IconShield, items: [
      { suffix: 'serviceaccounts', label: 'Service Accounts' },
      // ClusterRoles/ClusterRoleBindings are cluster-scoped — same pattern as PVs above.
      { suffix: 'clusterroles', label: 'Cluster Roles', clusterScoped: true },
      { suffix: 'roles', label: 'Roles' },
      { suffix: 'clusterrolebindings', label: 'Cluster Role Bindings', clusterScoped: true },
      { suffix: 'rolebindings', label: 'Role Bindings' },
    ],
  },
  {
    // Everything here shells out to the `helm` CLI on the backend (see
    // HelmCliService) — same trust tier as the Cluster Terminal.
    key: 'helm', label: 'Helm', Icon: IconHelm, items: [
      { suffix: 'helm/releases', label: 'Releases' },
      { suffix: 'helm/charts', label: 'Charts' },
    ],
  },
]

interface Props {
  onClose?: () => void
}

export function Sidebar({ onClose }: Props) {
  const { username, isAdmin, logout } = useAuth()
  const privilegedFeatures = usePrivilegedFeatures()
  const { theme, toggle: toggleTheme } = useTheme()
  const location = useLocation()
  const navigate = useNavigate()
  const terminalPanel = useTerminalPanel()

  const clusterMatch = location.pathname.match(/^\/clusters\/(\d+)/)
  const clusterId = clusterMatch ? clusterMatch[1] : '0'
  // Same reasoning as the namespaces query below: clusterId falls back to '0'
  // on every non-cluster page, and firing this there would be a wasted request
  // every time an admin is on, say, Settings > Clusters.
  const canOpenClusterTerminal = useTerminalPermission(clusterMatch ? clusterId : undefined, 'clusterTerminal')
  const nsMatch = location.pathname.match(/^\/clusters\/\d+\/namespaces\/([^/]+)\//)
  const urlNs = nsMatch ? nsMatch[1] : null

  // Remember the last namespace per cluster so leaving a namespaced page
  // doesn't force re-selecting it on the way back.
  const storageKey = `kubemind.ns.${clusterId}`
  const [storedNs, setStoredNs] = useState<string | null>(() => localStorage.getItem(storageKey))
  useEffect(() => { setStoredNs(localStorage.getItem(storageKey)) }, [storageKey])
  useEffect(() => {
    if (urlNs && urlNs !== '_') { localStorage.setItem(storageKey, urlNs); setStoredNs(urlNs) }
  }, [urlNs, storageKey])

  // Which nav group is expanded (remembered across navigations).
  const [openGroup, setOpenGroup] = useState<string>(() => localStorage.getItem('kubemind.navGroup') ?? 'workloads')
  const toggleGroup = (key: string) => {
    const next = openGroup === key ? '' : key
    setOpenGroup(next)
    localStorage.setItem('kubemind.navGroup', next)
  }

  const { data: clusters } = useQuery<Cluster[]>({
    queryKey: ['clusters'],
    queryFn: async () => (await api.get<Cluster[]>('/clusters')).data,
    staleTime: 30_000,
  })
  const { data: namespaces } = useQuery<Namespace[]>({
    queryKey: ['namespaces', clusterId],
    queryFn: async () => (await api.get<Namespace[]>(`/clusters/${clusterId}/namespaces`)).data,
    staleTime: 30_000,
    // The namespace picker only means anything on a /clusters/:id page anyway.
    // Without this, clusterId's fallback to '0' fired this on every page for
    // every user — a silent 403 for a USER, since the built-in cluster is
    // ADMIN-only.
    enabled: !!clusterMatch,
  })

  const remembered = storedNs && storedNs !== 'all' && namespaces && !namespaces.some((n) => n.name === storedNs)
    ? null : storedNs
  const currentNs = (urlNs && urlNs !== '_' ? urlNs : null) ?? remembered
  const currentCluster = clusters?.find((c) => String(c.id) === clusterId)

  // ADMIN never sees other users' clusters in the main list (see ClusterService
  // javadoc) — the pending-approval count comes from the separate, minimal
  // /clusters/pending endpoint instead.
  const { data: pendingClusters } = useQuery<PendingCluster[]>({
    queryKey: ['clusters', 'pending'],
    queryFn: async () => (await api.get<PendingCluster[]>('/clusters/pending')).data,
    enabled: isAdmin,
    staleTime: 30_000,
  })
  const pendingClusterCount = pendingClusters?.length ?? 0

  const { data: pods } = useQuery<Pod[]>({
    queryKey: ['pods', clusterId, currentNs ?? 'all'],
    queryFn: async () => (await api.get<Pod[]>(`/clusters/${clusterId}/namespaces/${currentNs ?? 'all'}/pods`)).data,
    enabled: !!clusterId && clusterId !== '0' && currentNs !== '_',
    refetchInterval: 15_000,
  })
  const alertPodCount = (pods ?? []).filter((p) => {
    if (p.phase === 'Succeeded' || p.phase === 'Completed') return false
    const allReady = p.containers.length === 0 || p.containers.every((c) => c.ready)
    if (p.phase === 'Running' && allReady) return false
    return p.phase === 'Failed' || p.lastTerminatedReason === 'OOMKilled' || p.containers.some((c) => !c.ready)
  }).length

  // A URL can name a cluster this user can't reach: a bookmark from when they
  // were an ADMIN, a link someone shared, or the built-in cluster (id 0) which
  // is ADMIN-only. Without this the app wedges — the picker falls back to
  // showing some other cluster while every request still goes to the one in the
  // URL and comes back 403, so the page just sits there.
  //
  // Gated on clusterMatch, not clusterId: clusterId defaults to '0' on every
  // page that isn't /clusters/:id/... (Clusters, Users, Audit log, ...), and a
  // USER's own cluster list never contains the built-in cluster (ADMIN-only).
  // Checking the fallback value against that list redirected USERs away from
  // every non-cluster-scoped page in the app, Clusters included.
  useEffect(() => {
    if (!clusters || !clusterMatch) return
    if (clusters.some((c) => String(c.id) === clusterId)) return
    navigate(clusters.length > 0 ? `/clusters/${clusters[0].id}/nodes` : '/settings/clusters',
      { replace: true })
  }, [clusters, clusterMatch, clusterId, navigate])

  const handleClusterChange = (e: React.ChangeEvent<HTMLSelectElement>) => {
    navigate(`/clusters/${e.target.value}/nodes`); onClose?.()
  }
  const handleNsChange = (e: React.ChangeEvent<HTMLSelectElement>) => {
    const ns = e.target.value
    if (!ns) return
    navigate(urlNs
      ? location.pathname.replace(`/namespaces/${urlNs}/`, `/namespaces/${ns}/`)
      : `/clusters/${clusterId}/namespaces/${ns}/pods`)
    onClose?.()
  }

  const linkClass = ({ isActive }: { isActive: boolean }) =>
    [
      'flex items-center gap-3 px-3 py-2 rounded-lg text-sm transition-colors',
      isActive ? 'bg-blue-500/15 text-blue-300 font-medium'
        : 'text-neutral-400 hover:bg-neutral-800/70 hover:text-neutral-100',
    ].join(' ')

  const subLinkClass = ({ isActive }: { isActive: boolean }) =>
    [
      'flex items-center justify-between pl-11 pr-3 py-1.5 rounded-lg text-[13px] transition-colors',
      isActive ? 'bg-blue-500/15 text-blue-300 font-medium'
        : 'text-neutral-400 hover:bg-neutral-800/70 hover:text-neutral-100',
    ].join(' ')

  const selectClass =
    'w-full text-sm border border-neutral-700 rounded-lg px-2.5 py-1.5 bg-neutral-800 text-neutral-200 ' +
    'focus:outline-none focus:ring-2 focus:ring-blue-500 focus:border-transparent'
  const label = 'block text-[10px] font-semibold text-neutral-500 uppercase tracking-widest mb-1.5'

  // Scrollbar only appears while actively scrolling (see .sidebar-scroll in index.css),
  // then fades back to invisible ~600ms after the last scroll event.
  const [navScrolling, setNavScrolling] = useState(false)
  const scrollTimeout = useRef<ReturnType<typeof setTimeout> | null>(null)
  const onNavScroll = () => {
    setNavScrolling(true)
    if (scrollTimeout.current) clearTimeout(scrollTimeout.current)
    scrollTimeout.current = setTimeout(() => setNavScrolling(false), 600)
  }
  useEffect(() => () => { if (scrollTimeout.current) clearTimeout(scrollTimeout.current) }, [])

  return (
    <aside className="flex flex-col h-full w-64 scheme-dark bg-neutral-900 select-none">
      {/* Brand */}
      <div className="flex items-center gap-2.5 px-5 h-14 border-b border-neutral-800 shrink-0">
        <Logo className="w-7 h-7" />
        <span className="text-[15px] font-semibold tracking-tight text-white">KubeMind</span>
      </div>

      {/* Cluster + namespace selectors */}
      <div className="px-4 py-3 border-b border-neutral-800 shrink-0 space-y-3">
        <div>
          <label className={label}>Cluster</label>
          <div className="flex items-center gap-2">
            <select value={clusterId} onChange={handleClusterChange} className={selectClass}>
              {clusters?.length === 0 && <option value="0">No clusters yet</option>}
              {(clusters ?? [{ id: 0, name: 'local', builtIn: true } as Cluster]).map((c) => (
                <option key={c.id} value={c.id} disabled={!!c.status && c.status !== 'APPROVED'}>
                  {c.name}{c.status === 'PENDING' ? ' (pending)' : c.status === 'REJECTED' ? ' (rejected)' : ''}
                </option>
              ))}
            </select>
            {currentCluster && !currentCluster.builtIn && (
              <span
                title={currentCluster.lastCheckOk === false ? 'Unreachable' : 'Healthy'}
                className={`shrink-0 w-2 h-2 rounded-full ${currentCluster.lastCheckOk === false ? 'bg-red-500'
                  : currentCluster.lastCheckOk === true ? 'bg-emerald-500' : 'bg-neutral-600'}`}
              />
            )}
          </div>
        </div>
        <div>
          <label className={label}>Namespace</label>
          <select value={currentNs ?? ''} onChange={handleNsChange} className={selectClass}>
            {/* Only shown while nothing is selected yet — once a namespace is picked,
                re-showing this placeholder in the list read as a second, redundant option. */}
            {!currentNs && <option value="">Select namespace…</option>}
            <option value="all">All namespaces</option>
            {/* A real namespace literally named "all" would otherwise collide with our
                "All namespaces" sentinel value above and show up as a visually duplicate entry. */}
            {namespaces?.filter((ns) => ns.name !== 'all').map((ns) => (
              <option key={ns.name} value={ns.name}>{ns.name}</option>
            ))}
          </select>
        </div>
        {isAdmin && currentNs && currentNs !== 'all' && (
          <Link
            to={`/clusters/${clusterId}/namespaces/${currentNs}/create`}
            onClick={onClose}
            className="flex items-center justify-center gap-1.5 w-full rounded-lg
                       bg-gradient-to-br from-blue-600 to-violet-600 px-3 py-2 text-sm font-medium
                       text-white hover:opacity-90 transition-opacity"
          >
            <IconPlus className="w-4 h-4" />
            Create resource
          </Link>
        )}
      </div>

      {/* Navigation */}
      <nav
        onScroll={onNavScroll}
        className={`sidebar-scroll flex-1 overflow-y-auto px-3 py-4 space-y-0.5 ${navScrolling ? 'is-scrolling' : ''}`}
      >
        {/* Cluster-wide */}
        <NavLink to={`/clusters/${clusterId}/nodes`} className={linkClass} onClick={onClose} end>
          <IconServer className="w-4 h-4 shrink-0" /> Nodes
        </NavLink>
        <NavLink to={`/clusters/${clusterId}/namespaces`} className={linkClass} onClick={onClose} end>
          <IconFolder className="w-4 h-4 shrink-0" /> Namespaces
        </NavLink>

        {/* Namespaced groups */}
        {GROUPS.map(({ key, label: groupLabel, Icon, items }) => {
          const expanded = openGroup === key
          const showGroupAlert = key === 'workloads' && alertPodCount > 0 && !expanded
          return (
            <div key={key}>
              <button
                onClick={() => toggleGroup(key)}
                className="w-full flex items-center gap-3 px-3 py-2 rounded-lg text-sm text-neutral-300
                           hover:bg-neutral-800/70 transition-colors"
              >
                <Icon className="w-4 h-4 shrink-0" />
                <span className="flex-1 text-left">{groupLabel}</span>
                {showGroupAlert && (
                  <span className="flex h-2 w-2 rounded-full bg-red-500 shrink-0 mr-1" title={`${alertPodCount} pod alerts`} />
                )}
                <IconChevronDown className={`w-3.5 h-3.5 text-neutral-500 transition-transform ${expanded ? '' : '-rotate-90'}`} />
              </button>
              {expanded && (
                <div className="mt-0.5 space-y-0.5">
                  {items.map((item) => {
                    const isPodsItem = item.suffix === 'pods' && alertPodCount > 0
                    return (
                      <NavLink
                        key={item.suffix}
                        to={item.clusterScoped
                          ? `/clusters/${clusterId}/${item.suffix}`
                          : `/clusters/${clusterId}/namespaces/${currentNs ?? '_'}/${item.suffix}`}
                        className={subLinkClass}
                        onClick={onClose}
                        end={item.clusterScoped}
                      >
                        <span>{item.label}</span>
                        {isPodsItem && (
                          <span
                            className="inline-flex items-center justify-center px-1.5 py-0.5 rounded-full text-[10px] font-bold bg-red-500/25 text-red-400 border border-red-500/30 shrink-0 leading-none"
                            title={`${alertPodCount} pod(s) with OOMKill/restarts`}
                          >
                            {alertPodCount}
                          </span>
                        )}
                      </NavLink>
                    )
                  })}
                </div>
              )}
            </div>
          )
        })}

        <div className="my-2 border-t border-neutral-800" />
        {/* "/settings" rather than its first tab, so the entry stays lit on all of them. */}
        <NavLink to="/settings" className={linkClass} onClick={onClose}>
          <IconSettings className="w-4 h-4 shrink-0" /> Settings
          {isAdmin && pendingClusterCount > 0 && (
            <span
              className="ml-auto inline-flex items-center justify-center px-1.5 py-0.5 rounded-full text-[10px]
                         font-bold bg-amber-500/25 text-amber-400 border border-amber-500/30 shrink-0 leading-none"
              title={`${pendingClusterCount} cluster request(s) awaiting approval`}
            >
              {pendingClusterCount}
            </span>
          )}
        </NavLink>

        {isAdmin && (
          <>
            <NavLink to="/audit" className={linkClass} onClick={onClose}>
              <IconClipboard className="w-4 h-4 shrink-0" /> Audit log
            </NavLink>
            <NavLink to={`/clusters/${clusterId}/runbooks`} className={linkClass} onClick={onClose}>
              <IconLayers className="w-4 h-4 shrink-0" /> Runbooks
            </NavLink>
            {/* Provisions a cluster-admin ServiceAccount for the session, so it
                simply doesn't exist on a deployment running without cluster-admin. */}
            {privilegedFeatures && (
              <button
                onClick={() => { if (canOpenClusterTerminal) { terminalPanel.openClusterTerminal(clusterId); onClose?.() } }}
                disabled={!canOpenClusterTerminal}
                title={canOpenClusterTerminal ? undefined
                  : "Your kubeconfig for this cluster can't create a ClusterRoleBinding, "
                    + 'which the Cluster Terminal needs.'}
                className="flex items-center gap-3 px-3 py-2 rounded-lg text-sm w-full text-left
                           text-neutral-400 hover:bg-neutral-800/70 hover:text-neutral-100 transition-colors
                           disabled:opacity-50 disabled:cursor-not-allowed disabled:hover:bg-transparent disabled:hover:text-neutral-400"
              >
                <IconTerminal className="w-4 h-4 shrink-0" /> Cluster Terminal
              </button>
            )}
          </>
        )}
      </nav>

      {/* User footer */}
      <div className="shrink-0 flex items-center justify-between gap-2 px-4 py-3 border-t border-neutral-800">
        <div className="min-w-0">
          <Link to="/settings/account" onClick={onClose} title="My account"
            className="block text-sm font-medium text-neutral-200 truncate hover:underline">{username}</Link>
          <button onClick={() => { logout(); onClose?.() }}
            className="mt-0.5 text-xs text-neutral-500 hover:text-neutral-300 transition-colors">
            Sign out
          </button>
        </div>
        <button
          onClick={toggleTheme}
          title={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}
          aria-label={theme === 'dark' ? 'Switch to light mode' : 'Switch to dark mode'}
          className="shrink-0 p-1.5 rounded-md text-neutral-400 hover:text-neutral-200 hover:bg-neutral-800 transition-colors"
        >
          {theme === 'dark' ? <IconSun className="w-4 h-4" /> : <IconMoon className="w-4 h-4" />}
        </button>
      </div>
    </aside>
  )
}
