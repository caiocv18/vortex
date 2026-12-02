import { describe, expect, it } from 'vitest'
import {
  authColorThemes,
  availableAuthThemes,
  buildTheme,
  defaultAuthTheme,
  getAuthThemeByName,
} from '../colorThemes'
// Os temas como eram escritos à mão antes do gerador; o gerador tem de reproduzi-los um a um
import before from './authColorThemes.before.json'

describe('colorThemes', () => {
  it('reproduces every theme that was written by hand', () => {
    expect(authColorThemes).toEqual(before)
    expect(availableAuthThemes).toEqual(Object.keys(before))
  })

  it('derives the css variables from shades 500, 600 and 400 by default', () => {
    const theme = buildTheme('teste', { displayName: 'Teste', primary: 'blue', secondary: 'sky' })

    expect(theme.cssVars.primaryColor).toBe(theme.primary[500])
    expect(theme.cssVars.primaryDark).toBe(theme.primary[600])
    expect(theme.cssVars.primaryLight).toBe(theme.primary[400])
    expect(theme.cssVars.secondaryColor).toBe(theme.secondary[500])
  })

  it('finds a theme by name and returns null for an unknown one', () => {
    expect(getAuthThemeByName(defaultAuthTheme)?.displayName).toBe('Verde')
    expect(getAuthThemeByName('inexistente')).toBeNull()
  })
})
