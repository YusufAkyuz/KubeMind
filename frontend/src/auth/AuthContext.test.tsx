import { describe, it, expect, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import { AxiosError, type InternalAxiosRequestConfig } from 'axios'
import { AuthProvider, useAuth } from './AuthContext'
import { api } from '../api/client'

// The real client with a fake server behind it, since the interceptor is the point.
let signedIn: boolean
let asked: string[]

function answer(config: InternalAxiosRequestConfig, status: number, data: unknown) {
  const response = { data, status, statusText: '', headers: {}, config }
  return status < 400 ? Promise.resolve(response)
    : Promise.reject(new AxiosError('refused', undefined, config, null, response))
}

beforeEach(() => {
  signedIn = true
  asked = []
  api.defaults.adapter = (config) => {
    asked.push(config.url ?? '')
    return config.url === '/auth/me' && signedIn
      ? answer(config, 200, { username: 'bob', role: 'USER' })
      : answer(config, 401, {})
  }
})

const Who = () => <p>{useAuth().username ?? 'signed out'}</p>

async function open() {
  render(<AuthProvider><Who /></AuthProvider>)
  await screen.findByText('bob')
}

describe('AuthProvider when a request is refused with a 401', () => {
  it('signs out once the server confirms the session is over', async () => {
    await open()
    signedIn = false
    await api.get('/clusters').catch(() => {})
    expect(await screen.findByText('signed out')).toBeInTheDocument()
  })

  it('stays signed in when the 401 was about something else', async () => {
    await open()
    await api.post('/helm/repos').catch(() => {})
    await waitFor(() => expect(asked).toEqual(['/auth/me', '/helm/repos', '/auth/me']))
    expect(screen.getByText('bob')).toBeInTheDocument()
  })

  it('does not ask again because of a failed sign-in', async () => {
    await open()
    await api.post('/auth/login').catch(() => {})
    expect(asked).toEqual(['/auth/me', '/auth/login'])
  })
})
