import { vi } from 'vitest'

// O Vuetify decide os breakpoints pelo matchMedia quando ele existe, e o do jsdom (31.1 em diante) responde
// sempre pela mesma tela de 1024 x 768. vi.unstubAllGlobals() desfaz os dois valores.
export function setViewportWidth(width: number) {
  vi.stubGlobal('innerWidth', width)
  vi.stubGlobal('matchMedia', (query: string) => ({
    media: query,
    matches: width >= Number(/\(min-width:\s*([\d.]+)px\)/.exec(query)?.[1] ?? Infinity),
    addEventListener: () => {},
    removeEventListener: () => {},
  }))
}
