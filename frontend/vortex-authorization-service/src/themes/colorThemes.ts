// Definições de temas de cores para o sistema Vortex - Frontend de Autorização
// Sincronizado com frontend/vortex-application-service/src/themes/colorThemes.ts

type Shade = 50 | 100 | 200 | 300 | 400 | 500 | 600 | 700 | 800 | 900
type ColorScale = Record<Shade, string>

export type AuthColorTheme = {
  name: string
  displayName: string
  primary: ColorScale
  secondary: ColorScale
  cssVars: {
    primaryColor: string
    primaryDark: string
    primaryLight: string
    secondaryColor: string
    secondaryDark: string
    secondaryLight: string
    successColor: string
    errorColor: string
    warningColor: string
    infoColor: string
  }
}

const SHADES: Shade[] = [50, 100, 200, 300, 400, 500, 600, 700, 800, 900]

// Escalas do Tailwind, de 50 a 900
const SCALES = {
  red: ['#fef2f2', '#fee2e2', '#fecaca', '#fca5a5', '#f87171', '#ef4444', '#dc2626', '#b91c1c', '#991b1b', '#7f1d1d'],
  pink: ['#fdf2f8', '#fce7f3', '#fbcfe8', '#f9a8d4', '#f472b6', '#ec4899', '#db2777', '#be185d', '#9d174d', '#831843'],
  rose: ['#fff1f2', '#ffe4e6', '#fecdd3', '#fda4af', '#fb7185', '#f43f5e', '#e11d48', '#be123c', '#9f1239', '#881337'],
  green: ['#f0fdf4', '#dcfce7', '#bbf7d0', '#86efac', '#4ade80', '#22c55e', '#16a34a', '#15803d', '#166534', '#14532d'],
  teal: ['#f0fdfa', '#ccfbf1', '#99f6e4', '#5eead4', '#2dd4bf', '#14b8a6', '#0d9488', '#0f766e', '#115e59', '#134e4a'],
  blue: ['#eff6ff', '#dbeafe', '#bfdbfe', '#93c5fd', '#60a5fa', '#3b82f6', '#2563eb', '#1d4ed8', '#1e40af', '#1e3a8a'],
  sky: ['#f0f9ff', '#e0f2fe', '#bae6fd', '#7dd3fc', '#38bdf8', '#0ea5e9', '#0284c7', '#0369a1', '#075985', '#0c4a6e'],
  cyan: ['#ecfeff', '#cffafe', '#a5f3fc', '#67e8f9', '#22d3ee', '#06b6d4', '#0891b2', '#0e7490', '#155e75', '#164e63'],
  orange: ['#fff7ed', '#ffedd5', '#fed7aa', '#fdba74', '#fb923c', '#f97316', '#ea580c', '#c2410c', '#9a3412', '#7c2d12'],
  yellow: ['#fefce8', '#fef9c3', '#fef08a', '#fde047', '#facc15', '#eab308', '#ca8a04', '#a16207', '#854d0e', '#713f12'],
  purple: ['#faf5ff', '#f3e8ff', '#e9d5ff', '#d8b4fe', '#c084fc', '#a855f7', '#9333ea', '#7c3aed', '#6b21a8', '#581c87'],
  slate: ['#f8fafc', '#f1f5f9', '#e2e8f0', '#cbd5e1', '#94a3b8', '#64748b', '#475569', '#334155', '#1e293b', '#0f172a'],
  gray: ['#f9fafb', '#f3f4f6', '#e5e7eb', '#d1d5db', '#9ca3af', '#6b7280', '#4b5563', '#374151', '#1f2937', '#111827'],
  // Cinza deslocado um tom para o claro, com branco puro no 50
  white: ['#ffffff', '#f9fafb', '#f3f4f6', '#e5e7eb', '#d1d5db', '#9ca3af', '#6b7280', '#4b5563', '#374151', '#1f2937'],
}

type ScaleName = keyof typeof SCALES
type CssVars = AuthColorTheme['cssVars']

type ThemeSpec = {
  displayName: string
  primary: ScaleName
  secondary: ScaleName
  // Tons de onde saem cor, escuro e claro; o padrão é 500, 600 e 400
  primaryShades?: [Shade, Shade, Shade]
  cssVars?: Partial<CssVars>
}

const DEFAULT_SHADES: [Shade, Shade, Shade] = [500, 600, 400]
const SEMANTIC = { successColor: '#10b981', errorColor: '#ef4444', warningColor: '#f59e0b', infoColor: '#3b82f6' }

function toScale(name: ScaleName): ColorScale {
  const hexes = SCALES[name]
  return Object.fromEntries(SHADES.map((shade, i) => [shade, hexes[i]])) as ColorScale
}

export function buildTheme(name: string, spec: ThemeSpec): AuthColorTheme {
  const primary = toScale(spec.primary)
  const secondary = toScale(spec.secondary)
  const [color, dark, light] = spec.primaryShades ?? DEFAULT_SHADES
  return {
    name,
    displayName: spec.displayName,
    primary,
    secondary,
    cssVars: {
      primaryColor: primary[color],
      primaryDark: primary[dark],
      primaryLight: primary[light],
      secondaryColor: secondary[500],
      secondaryDark: secondary[600],
      secondaryLight: secondary[400],
      ...SEMANTIC,
      ...spec.cssVars,
    },
  }
}

const THEME_SPECS: Record<string, ThemeSpec> = {
  vermelho: { displayName: 'Vermelho', primary: 'red', secondary: 'pink' },
  verde: { displayName: 'Verde', primary: 'green', secondary: 'teal', cssVars: { successColor: '#22c55e' } },
  azul: { displayName: 'Azul', primary: 'blue', secondary: 'sky' },
  laranja: { displayName: 'Laranja', primary: 'orange', secondary: 'yellow', cssVars: { warningColor: '#f97316' } },
  roxo: { displayName: 'Roxo', primary: 'purple', secondary: 'slate', cssVars: { infoColor: '#a855f7' } },
  rosa: { displayName: 'Rosa', primary: 'pink', secondary: 'rose' },
  azulClaro: { displayName: 'Azul Claro', primary: 'sky', secondary: 'cyan', cssVars: { infoColor: '#0ea5e9' } },
  azulEscuro: {
    displayName: 'Azul Escuro',
    primary: 'slate',
    secondary: 'sky',
    primaryShades: [700, 800, 500],
    cssVars: { infoColor: '#0ea5e9' },
  },
  amarelo: { displayName: 'Amarelo', primary: 'yellow', secondary: 'orange', cssVars: { warningColor: '#eab308' } },
  cinza: { displayName: 'Cinza', primary: 'gray', secondary: 'slate' },
  preto: {
    displayName: 'Preto',
    primary: 'gray',
    secondary: 'slate',
    primaryShades: [900, 900, 700],
    // O preto usa tons do cinza no secundário e preto puro no escuro, fora das escalas
    cssVars: { primaryDark: '#000000', secondaryColor: '#4b5563', secondaryDark: '#374151', secondaryLight: '#6b7280' },
  },
  branco: {
    displayName: 'Branco',
    primary: 'white',
    secondary: 'sky',
    primaryShades: [100, 300, 50],
    cssVars: { infoColor: '#0ea5e9' },
  },
}

export const authColorThemes: Record<string, AuthColorTheme> = Object.fromEntries(
  Object.entries(THEME_SPECS).map(([name, spec]) => [name, buildTheme(name, spec)]),
)

// Função para obter tema por nome
export function getAuthThemeByName(themeName: string): AuthColorTheme | null {
  return authColorThemes[themeName] || null
}

// Lista de temas disponíveis
export const availableAuthThemes = Object.keys(authColorThemes)

// Tema padrão (verde - original do Vortex)
export const defaultAuthTheme = 'verde'
