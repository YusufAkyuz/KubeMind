import { describe, it, expect, vi, beforeEach } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { AiSettingsPage } from './AiSettingsPage'
import { renderWithProviders } from '../test/renderWithProviders'
import { mockGet } from '../test/mockApi'

const { mockApi } = vi.hoisted(() => ({
  mockApi: { get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn() },
}))
vi.mock('../api/client', () => ({ api: mockApi, apiErrorMessage: () => 'server says no' }))

const DEFAULTS = {
  editable: true, canStoreKey: true, provider: 'ollama', model: '', baseUrl: '', apiKeySet: false,
  backgroundSummaries: null, backgroundSummariesEditable: true,
  ollamaModel: 'qwen', ollamaBaseUrl: 'http://localhost:11434', updatedBy: null, updatedAt: null,
}
const ANTHROPIC = {
  ...DEFAULTS, provider: 'anthropic', model: 'some-model', apiKeySet: true,
  updatedBy: 'root', updatedAt: '2026-12-10T10:00:00Z',
}

async function open(settings: object) {
  mockGet(mockApi, { '/auth/me': { username: 'root', role: 'ADMIN' }, '/settings/ai': settings })
  renderWithProviders(<AiSettingsPage />)
  return screen.findByLabelText('Provider')
}

beforeEach(() => Object.values(mockApi).forEach((m) => m.mockReset()))

describe('AiSettingsPage', () => {
  it('tests and saves a hosted provider, then forgets the key', async () => {
    const provider = await open(DEFAULTS)
    await userEvent.selectOptions(provider, 'anthropic')

    expect(screen.getByText(/go to this provider/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()

    await userEvent.type(screen.getByLabelText('Model'), 'some-model')
    await userEvent.type(screen.getByLabelText('API key'), 'sk-x')
    const sent = { provider: 'anthropic', model: 'some-model', baseUrl: '', apiKey: 'sk-x', backgroundSummaries: null }

    mockApi.post.mockResolvedValue({ data: { ok: true, message: 'Anthropic answered' } })
    await userEvent.click(screen.getByRole('button', { name: 'Test connection' }))
    expect(await screen.findByText('Anthropic answered')).toBeInTheDocument()
    expect(mockApi.post).toHaveBeenCalledWith('/settings/ai/test', sent)

    mockApi.put.mockResolvedValue({ data: ANTHROPIC })
    await userEvent.click(screen.getByRole('button', { name: 'Save' }))
    await waitFor(() => expect(mockApi.put).toHaveBeenCalledWith('/settings/ai', sent))
    await waitFor(() => expect(screen.getByLabelText('API key')).toHaveValue(''))
    expect(screen.getByPlaceholderText(/Leave empty to keep it/)).toBeInTheDocument()
  })

  it('drops a test result once a value changes', async () => {
    await open(ANTHROPIC)
    mockApi.post.mockResolvedValue({ data: { ok: true, message: 'Anthropic answered' } })
    await userEvent.click(screen.getByRole('button', { name: 'Test connection' }))
    await screen.findByText('Anthropic answered')

    await userEvent.type(screen.getByLabelText('Model'), '-2')

    expect(screen.queryByText('Anthropic answered')).not.toBeInTheDocument()
  })

  it('asks for the key again when the address changes', async () => {
    await open(ANTHROPIC)
    expect(screen.getByRole('button', { name: 'Save' })).toBeEnabled()

    await userEvent.type(screen.getByLabelText('Address'), 'https://proxy.example')

    expect(screen.getByText(/belongs to a different provider or address/)).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Save' })).toBeDisabled()
  })

  it('is read-only while the server decides', async () => {
    expect(await open({ ...ANTHROPIC, editable: false, backgroundSummariesEditable: false })).toBeDisabled()

    expect(screen.getByLabelText('API key')).toBeDisabled()
    expect(screen.getByText(/can't be changed here/)).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: 'Save' })).not.toBeInTheDocument()
  })

  it('shows why saving failed', async () => {
    await open(ANTHROPIC)
    mockApi.put.mockRejectedValue(new Error('400'))
    await userEvent.click(screen.getByRole('button', { name: 'Save' }))
    expect(await screen.findByText('server says no')).toBeInTheDocument()
  })
})
