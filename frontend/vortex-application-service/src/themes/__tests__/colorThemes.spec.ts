import { describe, it, expect } from 'vitest'
import { availableThemes, colorThemes, defaultTheme, getThemeByName } from '../colorThemes'

const STATUS_COLORS = ['error', 'info', 'success', 'warning'] as const

// No v-alert e no v-chip tonais, o Vuetify escreve na cor do tema sobre a mesma cor a 12%
// (activated-opacity) por cima da superfície do card
const TONAL_OPACITY = 0.12

// WCAG 2.2, critério 1.4.3 (AA), texto de tamanho normal
const MIN_TEXT_CONTRAST = 4.5

type Rgb = [number, number, number]

function rgb(hex: string): Rgb {
  const value = Number.parseInt(hex.slice(1), 16)
  return [(value >> 16) & 255, (value >> 8) & 255, value & 255]
}

function luminance(color: Rgb): number {
  const [r, g, b] = color.map((channel) => {
    const c = channel / 255
    return c <= 0.04045 ? c / 12.92 : ((c + 0.055) / 1.055) ** 2.4
  }) as Rgb
  return 0.2126 * r + 0.7152 * g + 0.0722 * b
}

function contrast(a: Rgb, b: Rgb): number {
  const [la, lb] = [luminance(a), luminance(b)]
  return (Math.max(la, lb) + 0.05) / (Math.min(la, lb) + 0.05)
}

function tonalContrast(color: string, surface: string): number {
  const text = rgb(color)
  const base = rgb(surface)
  const background = text.map(
    (channel, i) => channel * TONAL_OPACITY + base[i]! * (1 - TONAL_OPACITY),
  ) as Rgb
  return contrast(text, background)
}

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

  // Regressão: no tema claro, o texto dos avisos ficava entre 2,08:1 e 3,50:1
  describe.each(availableThemes)('status colors of the %s theme', (name) => {
    it.each(['light', 'dark'] as const)('stay readable on a tonal alert, %s variant', (mode) => {
      const palette = colorThemes[name]![mode]

      for (const status of STATUS_COLORS) {
        expect
          .soft(
            tonalContrast(palette[status], palette.surface),
            `${status} ${palette[status]} sobre ${palette.surface}`,
          )
          .toBeGreaterThanOrEqual(MIN_TEXT_CONTRAST)
      }
    })
  })
})
