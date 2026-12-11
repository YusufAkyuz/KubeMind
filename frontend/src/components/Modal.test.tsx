import { describe, it, expect, vi } from 'vitest'
import { screen } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { renderWithProviders } from '../test/renderWithProviders'
import { DetailDrawer } from './DetailDrawer'
import { Modal } from './Modal'

vi.mock('../api/client', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/client')>()),
  api: { get: vi.fn().mockResolvedValue({ data: {} }) },
}))

function renderOverDrawer() {
  const closeDrawer = vi.fn()
  const closeModal = vi.fn()
  renderWithProviders(
    <DetailDrawer open title="my-pod" onClose={closeDrawer}>
      <Modal open title="Edit YAML" onClose={closeModal}>content</Modal>
    </DetailDrawer>,
  )
  return { closeDrawer, closeModal }
}

describe('Modal opened from the detail drawer', () => {
  it('is rendered outside the drawer, which would otherwise clip and cover it', () => {
    renderOverDrawer()
    const drawer = screen.getByRole('dialog', { name: 'my-pod' })
    const modal = screen.getByRole('dialog', { name: 'Edit YAML' })
    expect(drawer).not.toContainElement(modal)
  })

  it('takes Escape for itself and leaves the drawer open', async () => {
    const { closeDrawer, closeModal } = renderOverDrawer()
    await userEvent.setup().keyboard('{Escape}')
    expect(closeModal).toHaveBeenCalledTimes(1)
    expect(closeDrawer).not.toHaveBeenCalled()
  })
})
