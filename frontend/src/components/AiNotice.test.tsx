import { describe, it, expect, vi, beforeEach } from 'vitest'
import { screen, waitFor } from '@testing-library/react'
import { AiDataNotice } from './AiNotice'
import { ExplainPanel } from './ExplainPanel'
import { renderWithProviders } from '../test/renderWithProviders'
import { mockGet } from '../test/mockApi'

const { mockApi } = vi.hoisted(() => ({
  mockApi: { get: vi.fn(), post: vi.fn(), put: vi.fn(), patch: vi.fn(), delete: vi.fn() },
}))
vi.mock('../api/client', () => ({ api: mockApi, apiErrorMessage: () => 'error' }))

const ANTHROPIC = { provider: 'Anthropic', model: 'm', host: 'api.anthropic.com', external: true }

function mockInfo(info: unknown) {
  mockGet(mockApi, { '/auth/me': { username: 'bob', role: 'USER' }, '/ai/info': info })
}

beforeEach(() => {
  mockApi.get.mockReset()
  mockApi.post.mockReset()
})

describe('AiDataNotice', () => {
  it('names the provider and host when requests leave the network', async () => {
    mockInfo(ANTHROPIC)
    renderWithProviders(<AiDataNotice />)

    expect(await screen.findByText(/go to Anthropic \(api\.anthropic\.com\)/)).toBeInTheDocument()
    expect(screen.queryByText(/what you write/)).not.toBeInTheDocument()
  })

  it('admits that typed text is not redacted', async () => {
    mockInfo(ANTHROPIC)
    renderWithProviders(<AiDataNotice typed />)

    expect(await screen.findByText(/what you write to the AI is sent as is/)).toBeInTheDocument()
  })

  it('names a custom server once, not twice', async () => {
    mockInfo({ provider: 'openrouter.ai', model: 'm', host: 'openrouter.ai', external: true })
    renderWithProviders(<AiDataNotice />)

    expect(await screen.findByText(/go to openrouter\.ai\. /)).toBeInTheDocument()
  })

  it('stays quiet when the model is local', async () => {
    mockInfo({ provider: 'Ollama', model: 'qwen', host: 'localhost', external: false })
    renderWithProviders(<AiDataNotice />)

    await waitFor(() => expect(mockApi.get).toHaveBeenCalledWith('/ai/info'))
    expect(screen.queryByText(/AI requests/)).not.toBeInTheDocument()
  })

  it('does not let a failed lookup pass for "local"', async () => {
    mockInfo(new Error('503'))
    renderWithProviders(<AiDataNotice />)

    expect(await screen.findByText(/Couldn't check where AI requests are sent/)).toBeInTheDocument()
  })
})

describe('ExplainPanel', () => {
  it('says where the data goes before anything is sent', async () => {
    mockInfo(ANTHROPIC)
    renderWithProviders(<ExplainPanel clusterId="0" namespace="default" kind="Pod" name="web-1" />)

    expect(await screen.findByText(/go to Anthropic/)).toBeInTheDocument()
    expect(mockApi.post).not.toHaveBeenCalled()
  })
})
