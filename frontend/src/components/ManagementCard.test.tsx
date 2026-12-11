import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import { ManagementCard, HelmReleaseManagementCard } from './ManagementCard'
import { ManagedChangeWarning } from './ManagedChangeWarning'
import { ManagedByBadge } from './ManagedByBadge'
import { renderWithProviders } from '../test/renderWithProviders'
import { mockGet } from '../test/mockApi'
import type { Management } from '../types/k8s'

const { mockApi } = vi.hoisted(() => ({
  mockApi: { get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn() },
}))
vi.mock('../api/client', () => ({ api: mockApi, apiErrorMessage: () => 'error' }))

const ME = { '/auth/me': { username: 'bob', role: 'ADMIN' } }
const PATH = '/clusters/0/namespaces/kubemind/resources/Deployment/api/management'

const ARGO: Management = {
  tool: 'ArgoCD',
  ownerKind: 'Application',
  ownerNamespace: 'argocd',
  ownerName: 'kubemind',
  via: null,
  source: { repoUrl: 'https://charts.example.com', path: null, chart: 'kubemind', revision: '0.5.1' },
  policy: { autoSync: true, selfHeal: true, prune: true, suspended: false, interval: null },
  syncStatus: 'Synced',
  resourceStatus: 'OutOfSync',
  ignoredFields: [],
  manualChanges: 'REVERTED_AUTOMATICALLY',
  consoleUrl: 'https://argocd.my.kubernetes/applications/argocd/kubemind',
}
const UNMANAGED: Management = {
  ...ARGO, tool: null, ownerKind: null, ownerNamespace: null, ownerName: null, source: null, policy: null,
  syncStatus: null, resourceStatus: null, manualChanges: 'KEPT', consoleUrl: null,
}

beforeEach(() => {
  mockApi.get.mockReset()
})

/** The drawer's answer to "who manages this, and will my change stick?" */
describe('ManagementCard', () => {
  it('shows the owner, its source and policy, and that manual changes are reverted', async () => {
    mockGet(mockApi, { ...ME, [PATH]: ARGO })
    renderWithProviders(<ManagementCard clusterId="0" namespace="kubemind" kind="Deployment" name="api" />)

    expect(await screen.findByText('Managed by Argo CD')).toBeInTheDocument()
    expect(screen.getByText('Application argocd/kubemind')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: 'https://charts.example.com' })).toHaveAttribute('href', 'https://charts.example.com')
    expect(screen.getByText('Self-heal on')).toBeInTheDocument()
    expect(screen.getByText('OutOfSync')).toBeInTheDocument()
    expect(screen.getByText('Manual changes are reverted by Argo CD within minutes.')).toBeInTheDocument()
    expect(screen.getByRole('link', { name: /Open in Argo CD/ }))
      .toHaveAttribute('href', 'https://argocd.my.kubernetes/applications/argocd/kubemind')
  })

  it('names the object the answer came from for a pod', async () => {
    mockGet(mockApi, { ...ME, '/clusters/0/namespaces/kubemind/resources/Pod/api-x/management': { ...ARGO, via: 'Deployment/api' } })
    renderWithProviders(<ManagementCard clusterId="0" namespace="kubemind" kind="Pod" name="api-x" />)

    expect(await screen.findByText('Deployment/api')).toBeInTheDocument()
  })

  it('stays out of the drawer for an unmanaged object or a failed lookup', async () => {
    mockGet(mockApi, { ...ME, [PATH]: UNMANAGED })
    const { container } = renderWithProviders(<ManagementCard clusterId="0" namespace="kubemind" kind="Deployment" name="api" />)
    await waitFor(() => expect(mockApi.get).toHaveBeenCalledWith(PATH))
    expect(container.querySelector('section')).toBeNull()

    mockGet(mockApi, { ...ME, [PATH]: new Error('403') })
    renderWithProviders(<ManagementCard clusterId="0" namespace="kubemind" kind="Deployment" name="api" />)
    await waitFor(() => expect(mockApi.get).toHaveBeenCalledTimes(4))
    expect(screen.queryByText(/Managed by/)).not.toBeInTheDocument()
  })

  it('never links a console URL that is not http(s)', async () => {
    mockGet(mockApi, { ...ME, [PATH]: { ...ARGO, consoleUrl: 'javascript:alert(1)' } })
    renderWithProviders(<ManagementCard clusterId="0" namespace="kubemind" kind="Deployment" name="api" />)

    await screen.findByText('Managed by Argo CD')
    expect(screen.queryByRole('link', { name: /Open in/ })).not.toBeInTheDocument()
  })

  it('on the Helm page, shows up only when something other than Helm deploys the release', async () => {
    const helmPath = '/clusters/0/namespaces/kubemind/helm/releases/kubemind/management'
    mockGet(mockApi, { ...ME, [helmPath]: ARGO })
    renderWithProviders(<HelmReleaseManagementCard clusterId="0" namespace="kubemind" release="kubemind" />)
    expect(await screen.findByText('Managed by Argo CD')).toBeInTheDocument()
  })
})

describe('ManagedChangeWarning', () => {
  it('warns inside a dialog that the change will be reverted', async () => {
    mockGet(mockApi, { ...ME, [PATH]: ARGO })
    renderWithProviders(<ManagedChangeWarning clusterId="0" ns="kubemind" kind="Deployment" name="api" action="edit" />)

    expect(await screen.findByRole('alert')).toHaveTextContent('your change will be reverted within minutes')
  })

  it('says nothing for an unmanaged object', async () => {
    mockGet(mockApi, { ...ME, [PATH]: UNMANAGED })
    renderWithProviders(<ManagedChangeWarning clusterId="0" ns="kubemind" kind="Deployment" name="api" action="edit" />)

    await waitFor(() => expect(mockApi.get).toHaveBeenCalledWith(PATH))
    expect(screen.queryByRole('alert')).not.toBeInTheDocument()
    expect(screen.queryByRole('note')).not.toBeInTheDocument()
  })
})

describe('ManagedByBadge', () => {
  it('labels a row with its owner', () => {
    render(<ManagedByBadge managedBy={{ tool: 'ArgoCD', kind: 'Application', namespace: null, name: 'kubemind' }} />)
    expect(screen.getByText('Argo CD')).toHaveAttribute('title', 'Managed by Argo CD — Application kubemind')
  })

  it('renders nothing for an unmanaged row', () => {
    const { container } = render(<ManagedByBadge managedBy={null} />)
    expect(container.querySelector('span[title^="Managed by"]')).toBeNull()
  })
})
