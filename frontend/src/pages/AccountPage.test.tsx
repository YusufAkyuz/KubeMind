import { describe, it, expect, vi, beforeEach } from 'vitest'
import { screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { AccountPage } from './AccountPage'
import { renderWithProviders } from '../test/renderWithProviders'
import { mockGet } from '../test/mockApi'

const { mockApi } = vi.hoisted(() => ({
  mockApi: { get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn() },
}))
vi.mock('../api/client', () => ({ api: mockApi, apiErrorMessage: () => 'The current password is wrong.' }))

function open(passwordSource: string, role = 'USER') {
  mockGet(mockApi, {
    '/auth/me': { username: 'bob', role },
    '/account': { username: 'bob', role, passwordSource },
  })
  renderWithProviders(<AccountPage />, { route: '/settings/account' })
}

async function fill(current: string, next: string, repeat = next) {
  await userEvent.type(await screen.findByLabelText('Current password'), current)
  await userEvent.type(screen.getByLabelText(/^New password/), next)
  await userEvent.type(screen.getByLabelText('Repeat new password'), repeat)
}

const submit = () => screen.getByRole('button', { name: 'Change password' })
const tabs = async () => within(await screen.findByRole('navigation', { name: 'Settings' }))
  .getAllByRole('link').map((l) => l.textContent)

beforeEach(() => Object.values(mockApi).forEach((m) => m.mockReset()))

describe('AccountPage', () => {
  it('changes the password and clears the form', async () => {
    open('KUBEMIND')
    mockApi.put.mockResolvedValue({})
    await fill('old-password', 'new-password')
    await userEvent.click(submit())

    await waitFor(() => expect(mockApi.put).toHaveBeenCalledWith('/account/password',
      { currentPassword: 'old-password', newPassword: 'new-password' }))
    await waitFor(() => expect(screen.getByLabelText('Current password')).toHaveValue(''))
  })

  it('does not send passwords that differ', async () => {
    open('KUBEMIND')
    await fill('old-password', 'new-password', 'new-passwrod')

    expect(screen.getByText(/don’t match/)).toBeInTheDocument()
    expect(submit()).toBeDisabled()
  })

  it('says what the server objected to, and keeps what was typed', async () => {
    open('KUBEMIND')
    mockApi.put.mockRejectedValue(new Error('400'))
    await fill('wrong', 'new-password')
    await userEvent.click(submit())

    expect(await screen.findByText('The current password is wrong.')).toBeInTheDocument()
    expect(screen.getByLabelText('Repeat new password')).toHaveValue('new-password')
  })

  it.each([['SSO', /identity provider/], ['CONFIGURATION', /restored from there on every start/]])(
    'offers no form for a %s password', async (source, reason) => {
      open(source)
      expect(await screen.findByText(reason)).toBeInTheDocument()
      expect(screen.queryByLabelText('Current password')).not.toBeInTheDocument()
    })
})

describe('Settings tabs', () => {
  it('leaves the admin tabs out for a USER', async () => {
    open('KUBEMIND')
    expect(await tabs()).toEqual(['Clusters', 'My account'])
  })

  it('shows all of them to an ADMIN', async () => {
    open('KUBEMIND', 'ADMIN')
    await waitFor(async () => expect(await tabs()).toEqual(['Clusters', 'Users', 'AI', 'My account']))
  })
})
