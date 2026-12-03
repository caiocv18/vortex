import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { buildAuthPageUrl, redirectToAuthPage, redirectToLoginPage } from '@/api/authService'

// O jsdom não navega: um location falso guarda o href que o app atribuiu
interface FakeLocation {
  origin: string
  pathname: string
  search: string
  href: string
}

describe('redirect to the auth app', () => {
  let location: FakeLocation

  beforeEach(() => {
    location = {
      origin: 'http://localhost:5173',
      pathname: '/movements',
      search: '?tab=2',
      href: 'http://localhost:5173/movements?tab=2#authData=old',
    }
    vi.stubGlobal('location', location)
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('sends the user to the requested page, returning to the current page without its fragment', () => {
    redirectToAuthPage('register')

    expect(location.href).toBe(buildAuthPageUrl('register', 'http://localhost:5173/movements?tab=2'))
  })

  it('sends the user to the login page', () => {
    redirectToLoginPage()

    expect(location.href).toBe(buildAuthPageUrl('login', 'http://localhost:5173/movements?tab=2'))
  })
})
