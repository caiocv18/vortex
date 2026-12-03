import { describe, it, expect } from 'vitest'
import { availableThemes, colorThemes, defaultTheme, getThemeByName } from '../colorThemes'

describe('colorThemes', () => {
  it('finds a theme by its name', () => {
    const theme = getThemeByName('azul')

    expect(theme?.displayName).toBe('Azul')
    expect(theme?.light.primary).toBe('#3182CE')
  })

  it('answers null for an unknown theme name', () => {
    expect(getThemeByName('turquesa')).toBeNull()
  })

  it('resolves the default theme and lists every theme', () => {
    expect(getThemeByName(defaultTheme)?.name).toBe('verde')
    expect(availableThemes).toEqual(Object.keys(colorThemes))
    expect(availableThemes).toContain(defaultTheme)
  })
})
