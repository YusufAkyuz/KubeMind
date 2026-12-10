import { describe, it, expect, vi, beforeEach } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { EditYamlButton } from './EditYamlButton'
import { renderWithProviders } from '../test/renderWithProviders'
import { mockGet } from '../test/mockApi'

const { mockApi } = vi.hoisted(() => ({
  mockApi: { get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn() },
}))
vi.mock('../api/client', () => ({ api: mockApi, apiErrorMessage: (_e: unknown, fallback: string) => fallback }))

const YAML_PATH = '/clusters/0/namespaces/default/resources/Secret/db-creds/yaml'

const MASKED = `apiVersion: v1
kind: Secret
metadata:
  name: db-creds
  namespace: default
data:
  password: "[REDACTED]"
`
const REVEALED = MASKED.replace('"[REDACTED]"', 'aHVudGVyMg==')

function mockBackend(role: 'ADMIN' | 'USER') {
  mockGet(mockApi, {
    '/auth/me': { username: 'bob', role },
    [YAML_PATH]: MASKED,
    [`${YAML_PATH}/reveal`]: REVEALED,
    // Nothing manages this Secret, and the cluster didn't say what bob may do:
    // both hooks fall back to "no warning" / "allowed".
    '/clusters/0/namespaces/default/resources/Secret/db-creds/management': new Error('404'),
    '/clusters/0/permissions': new Error('404'),
    '/config': new Error('404'),
  })
}

async function openEditor() {
  renderWithProviders(<EditYamlButton clusterId="0" ns="default" kind="Secret" name="db-creds" />)
  await userEvent.click(screen.getByRole('button', { name: 'Edit YAML' }))
  return (await screen.findByDisplayValue(/kind: Secret/)) as HTMLTextAreaElement
}

beforeEach(() => {
  mockApi.get.mockReset()
  mockApi.put.mockReset()
})

/** A Secret's values arrive masked; the editor must never save the mask in their place. */
describe('EditYamlButton — Secret', () => {
  it('shows the masked manifest and will not apply it, even once edited', async () => {
    mockBackend('ADMIN')
    const editor = await openEditor()

    expect(editor.value).toContain('[REDACTED]')
    expect(screen.getByText(/values are hidden/)).toBeInTheDocument()

    // An unrelated edit makes the document "changed" — the usual switch for Apply.
    await userEvent.type(editor, '# a note')

    expect(screen.getByRole('button', { name: 'Apply' })).toBeDisabled()
    expect(mockApi.put).not.toHaveBeenCalled()
  })

  it('lets an admin reveal through the audited endpoint rather than unmasking client-side', async () => {
    mockBackend('ADMIN')
    const editor = await openEditor()

    await userEvent.click(await screen.findByRole('button', { name: 'Reveal values' }))

    await waitFor(() => expect(editor.value).toContain('aHVudGVyMg=='))
    expect(mockApi.get).toHaveBeenCalledWith(`${YAML_PATH}/reveal`, expect.anything())
    expect(screen.queryByText(/values are hidden/)).not.toBeInTheDocument()
  })

  it('applies a revealed Secret once it has been changed', async () => {
    mockBackend('ADMIN')
    mockApi.put.mockResolvedValue({ data: {} })
    const editor = await openEditor()
    await userEvent.click(await screen.findByRole('button', { name: 'Reveal values' }))
    await waitFor(() => expect(editor.value).toContain('aHVudGVyMg=='))

    await userEvent.type(editor, '# rotated')
    await userEvent.click(screen.getByRole('button', { name: 'Apply' }))

    await waitFor(() => expect(mockApi.put).toHaveBeenCalledTimes(1))
    expect(mockApi.put.mock.calls[0][1]).toContain('aHVudGVyMg==')
    expect(mockApi.put.mock.calls[0][1]).not.toContain('[REDACTED]')
  })

  it('offers no reveal to a non-admin, and says who can', async () => {
    mockBackend('USER')
    await openEditor()

    expect(await screen.findByText(/An admin can reveal them/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Reveal values' })).not.toBeInTheDocument()
    expect(mockApi.get).not.toHaveBeenCalledWith(`${YAML_PATH}/reveal`, expect.anything())
  })

  it('lets a non-admin save once every mask has been replaced by hand', async () => {
    mockBackend('USER')
    mockApi.put.mockResolvedValue({ data: {} })
    const editor = await openEditor()

    await userEvent.clear(editor)
    await userEvent.type(editor, REVEALED.replace('aHVudGVyMg==', 'bmV3LXZhbHVl'))

    await userEvent.click(screen.getByRole('button', { name: 'Apply' }))
    await waitFor(() => expect(mockApi.put).toHaveBeenCalledTimes(1))
  })
})
