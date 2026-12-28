import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createVuetify } from 'vuetify'
import type { AxiosResponse } from 'axios'
import { relatoriosApi, tiposProdutoApi, type LucroPorProdutoDTO, type ProdutoPorTipoDTO, type TipoProdutoDTO } from '@/api'
import ReportsView from '@/views/ReportsView.vue'
import { okResponse } from '@/__tests__/pagedResponses'
import { CHART_OTHER_COLOR, CHART_SERIES_LIGHT } from '@/themes/chartPalette'

// A tela monta de verdade (stores, v-select, v-data-table); só o cliente da API é trocado. Os
// gráficos viram componentes que só guardam as props: o jsdom não tem canvas, e o que a tela
// decide (rótulos, valores, cores, opções) está todo nas props que ela passa ao vue-chartjs.
vi.mock('@/api', () => ({
  relatoriosApi: {
    gerarRelatorioProdutosPorTipo: vi.fn(),
    gerarRelatorioLucroPorProduto: vi.fn(),
  },
  tiposProdutoApi: {
    findAllTiposProduto: vi.fn(),
  },
}))

vi.mock('vue-chartjs', async () => {
  const { defineComponent, h } = await import('vue')
  const chart = (name: string) =>
    defineComponent({
      name,
      props: { data: { type: Object, required: true }, options: { type: Object, required: true } },
      setup: () => () => h('div', { class: `chart-${name.toLowerCase()}` }),
    })
  return { Bar: chart('Bar'), Pie: chart('Pie') }
})

const reportsApi = vi.mocked(relatoriosApi)
const typesApi = vi.mocked(tiposProdutoApi)

// O cliente gerado tipa a resposta como um DTO só, mas o backend devolve uma lista
const listResponse = <T>(items: T[]) => okResponse(items as unknown as T)

interface ChartData {
  labels: string[]
  datasets: { label: string; backgroundColor: string | string[]; data: number[]; borderColor?: string }[]
}
interface ChartOptions {
  plugins: { legend: { position: string; labels: { color: string } } }
  scales?: { x: { ticks: { color: string } } }
}

const types: TipoProdutoDTO[] = [
  { id: 1, nome: 'Eletrônicos' },
  { id: 2, nome: 'Móveis' },
]

let wrapper: VueWrapper | undefined

async function mountView() {
  wrapper = mount(ReportsView, {
    global: { plugins: [createPinia(), createVuetify()] },
  })
  await flushPromises()
  return wrapper
}

// Só a barra filha direta do conteúdo do card: o v-card e o campo do v-select também montam um
// VProgressLinear inativo nos loaders deles
const progressBar = () => wrapper!.find('.v-card-text > .v-progress-linear')
const text = () => wrapper!.text().replace(/\s+/g, ' ')
const card = (label: string) =>
  wrapper!.findAll('.v-card-text').find(c => c.find('.text-label-medium').exists() && c.text().startsWith(label))!
const cardValue = (label: string) => card(label).find('.text-headline-small').text().replace(/\s+/g, ' ')
const chartProps = (name: 'Bar' | 'Pie') => {
  const chart = wrapper!.findComponent({ name })
  return { data: chart.props('data') as ChartData, options: chart.props('options') as ChartOptions }
}

// Escolhe o tipo pelo menu do v-select, como o usuário faz; o menu vai por teleport para o body
async function selectType(name: string) {
  await wrapper!.find('.v-select .v-field').trigger('mousedown')
  await flushPromises()
  const option = Array.from(document.body.querySelectorAll<HTMLElement>('.v-overlay .v-list-item')).find(
    item => item.textContent?.trim() === name,
  )
  expect(option, `option ${name}`).toBeDefined()
  option!.click()
  await flushPromises()
}

describe('ReportsView', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    // O menu do v-select posiciona o overlay pelo visualViewport, que o jsdom não tem
    vi.stubGlobal('visualViewport', {
      width: window.innerWidth,
      height: window.innerHeight,
      offsetLeft: 0,
      offsetTop: 0,
      pageLeft: 0,
      pageTop: 0,
      scale: 1,
      addEventListener: vi.fn(),
      removeEventListener: vi.fn(),
    })
    // O menu do v-select mede o conteúdo por ResizeObserver, que o jsdom também não tem
    vi.stubGlobal(
      'ResizeObserver',
      class {
        observe = vi.fn()
        unobserve = vi.fn()
        disconnect = vi.fn()
      },
    )
    typesApi.findAllTiposProduto.mockResolvedValue(listResponse(types))
    reportsApi.gerarRelatorioLucroPorProduto.mockResolvedValue(listResponse<LucroPorProdutoDTO>([]))
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    document.body.innerHTML = ''
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('loads the product types and the profit report when it mounts', async () => {
    await mountView()

    expect(typesApi.findAllTiposProduto).toHaveBeenCalledOnce()
    expect(reportsApi.gerarRelatorioLucroPorProduto).toHaveBeenCalledOnce()
    expect(reportsApi.gerarRelatorioProdutosPorTipo).not.toHaveBeenCalled()
    expect(text()).toContain('Relatórios')
  })

  it('shows zero totals, a 0.0% margin and the no-sales message when nothing was sold', async () => {
    await mountView()

    expect(cardValue('Receita Total')).toBe('R$ 0,00')
    expect(cardValue('Custo Total')).toBe('R$ 0,00')
    expect(cardValue('Lucro Total')).toBe('R$ 0,00')
    expect(cardValue('Margem de Lucro')).toBe('0.0%')
    expect(text()).toContain('Nenhuma venda realizada ainda.')
    expect(wrapper!.findComponent({ name: 'Pie' }).exists()).toBe(false)
    // Sem tipo escolhido, nem gráfico nem aviso de tipo vazio
    expect(text()).not.toContain('Nenhum produto encontrado para este tipo.')
    expect(wrapper!.findComponent({ name: 'Bar' }).exists()).toBe(false)
  })

  it('shows the revenue the API added up, and takes cost and margin from it', async () => {
    reportsApi.gerarRelatorioLucroPorProduto.mockResolvedValue(
      listResponse<LucroPorProdutoDTO>([
        // O custo do Mouse subiu depois da venda: o lucro caiu, a receita não
        { id: 1, descricao: 'Mouse', totalUnidadesVendidas: 2, receitaTotal: 135, lucroTotal: 15 },
        { id: 2, descricao: 'Teclado', totalUnidadesVendidas: 1, receitaTotal: 65, lucroTotal: 35 },
        { id: 3, descricao: 'Cabo', totalUnidadesVendidas: 0 },
      ]),
    )
    await mountView()

    expect(cardValue('Receita Total')).toBe('R$ 200,00')
    expect(cardValue('Lucro Total')).toBe('R$ 50,00')
    expect(cardValue('Custo Total')).toBe('R$ 150,00')
    expect(cardValue('Margem de Lucro')).toBe('25.0%')
    expect(text()).not.toContain('Nenhuma venda realizada ainda.')
  })

  it('shows a sale below today\'s cost as a loss', async () => {
    reportsApi.gerarRelatorioLucroPorProduto.mockResolvedValue(
      listResponse<LucroPorProdutoDTO>([
        { id: 1, descricao: 'Mouse', totalUnidadesVendidas: 4, receitaTotal: 54, lucroTotal: -6 },
      ]),
    )
    await mountView()

    expect(cardValue('Receita Total')).toBe('R$ 54,00')
    expect(cardValue('Custo Total')).toBe('R$ 60,00')
    expect(cardValue('Lucro Total')).toBe('-R$ 6,00')
    expect(cardValue('Margem de Lucro')).toBe('-11.1%')
  })

  it('lists every product in the profit table, with a missing profit shown as R$ 0,00', async () => {
    reportsApi.gerarRelatorioLucroPorProduto.mockResolvedValue(
      listResponse<LucroPorProdutoDTO>([
        { id: 1, descricao: 'Mouse', lucroTotal: 12.5, totalUnidadesVendidas: 2 },
        { id: 2, descricao: 'Cabo', totalUnidadesVendidas: 1 },
      ]),
    )
    await mountView()

    const rows = wrapper!.findAll('tbody tr').map(r => r.findAll('td').map(td => td.text().replace(/\s+/g, ' ')))
    expect(rows).toEqual([
      ['Mouse', '2', 'R$ 12,50'],
      ['Cabo', '1', 'R$ 0,00'],
    ])
  })

  it('draws one pie slice per product by profit, folding the smallest ones into a grey "Outros"', async () => {
    const items: LucroPorProdutoDTO[] = [
      { id: 1, descricao: 'P10', lucroTotal: 10, totalUnidadesVendidas: 1 },
      { id: 2, descricao: 'P90', lucroTotal: 90, totalUnidadesVendidas: 1 },
      { id: 3, lucroTotal: 80, totalUnidadesVendidas: 1 },
      { id: 4, descricao: 'P70', lucroTotal: 70, totalUnidadesVendidas: 1 },
      { id: 5, descricao: 'Sem lucro', totalUnidadesVendidas: 1 },
      { id: 6, descricao: 'P60', lucroTotal: 60, totalUnidadesVendidas: 1 },
      { id: 7, descricao: 'P50', lucroTotal: 50, totalUnidadesVendidas: 1 },
      { id: 8, descricao: 'P40', lucroTotal: 40, totalUnidadesVendidas: 1 },
      { id: 9, descricao: 'P30', lucroTotal: 30, totalUnidadesVendidas: 1 },
    ]
    reportsApi.gerarRelatorioLucroPorProduto.mockResolvedValue(listResponse(items))
    await mountView()

    const { data, options } = chartProps('Pie')
    // Ordenado pelo lucro, maior primeiro; sem descrição vira rótulo vazio; os 2 menores
    // (10 e o sem lucro, contado como 0) viram "Outros"
    expect(data.labels).toEqual(['P90', '', 'P70', 'P60', 'P50', 'P40', 'P30', 'Outros'])
    expect(data.datasets[0]!.data).toEqual([90, 80, 70, 60, 50, 40, 30, 10])
    expect(data.datasets[0]!.backgroundColor).toEqual([...CHART_SERIES_LIGHT.slice(0, 7), CHART_OTHER_COLOR])
    // Contorno na cor do card do tema claro
    expect(data.datasets[0]!.borderColor).toBe('#FFFFFF')
    expect(options.plugins.legend.position).toBe('right')
    expect(options.plugins.legend.labels.color).toMatch(/^rgba\(/)
  })

  it('shows the progress bar instead of the no-sales message while the profit report loads', async () => {
    let resolve!: (value: AxiosResponse<LucroPorProdutoDTO>) => void
    reportsApi.gerarRelatorioLucroPorProduto.mockReturnValue(new Promise(r => { resolve = r }))
    await mountView()

    expect(progressBar().exists()).toBe(true)
    expect(text()).not.toContain('Nenhuma venda realizada ainda.')

    resolve(listResponse<LucroPorProdutoDTO>([]))
    await flushPromises()

    expect(progressBar().exists()).toBe(false)
    expect(text()).toContain('Nenhuma venda realizada ainda.')
  })

  it('shows the no-sales message when the profit report fails', async () => {
    reportsApi.gerarRelatorioLucroPorProduto.mockRejectedValue(new Error('Network Error'))
    await mountView()

    expect(text()).toContain('Nenhuma venda realizada ainda.')
    expect(progressBar().exists()).toBe(false)
    expect(console.error).toHaveBeenCalledWith('Erro ao carregar relatório de lucro:', 'Error: Network Error')
  })

  it('loads the report of the chosen type and draws stock and sales per product', async () => {
    reportsApi.gerarRelatorioProdutosPorTipo.mockResolvedValue(
      listResponse<ProdutoPorTipoDTO>([
        { id: 1, descricao: 'Notebook', quantidadeEmEstoque: 3, totalSaidas: 5 },
        { id: 2 },
      ]),
    )
    await mountView()

    await selectType('Móveis')

    expect(reportsApi.gerarRelatorioProdutosPorTipo).toHaveBeenCalledExactlyOnceWith(2)
    const { data, options } = chartProps('Bar')
    // Sem descrição vira rótulo vazio; sem estoque ou saídas, 0
    expect(data.labels).toEqual(['Notebook', ''])
    expect(data.datasets.map(d => d.label)).toEqual(['Estoque Atual', 'Total de Saídas'])
    expect(data.datasets[0]!.data).toEqual([3, 0])
    expect(data.datasets[1]!.data).toEqual([5, 0])
    expect(data.datasets.map(d => d.backgroundColor)).toEqual([CHART_SERIES_LIGHT[0], CHART_SERIES_LIGHT[1]])
    expect(options.plugins.legend.position).toBe('top')
    expect(options.scales!.x.ticks.color).toBe(options.plugins.legend.labels.color)
    expect(text()).toContain('Estoque: 3 | Saídas: 5')
    expect(text()).not.toContain('Nenhum produto encontrado para este tipo.')
  })

  it('shows the progress bar while the report of the type loads, then the empty-type message', async () => {
    let resolve!: (value: AxiosResponse<ProdutoPorTipoDTO>) => void
    reportsApi.gerarRelatorioProdutosPorTipo.mockReturnValue(new Promise(r => { resolve = r }))
    await mountView()

    await selectType('Eletrônicos')

    expect(reportsApi.gerarRelatorioProdutosPorTipo).toHaveBeenCalledExactlyOnceWith(1)
    expect(progressBar().exists()).toBe(true)
    expect(text()).not.toContain('Nenhum produto encontrado para este tipo.')

    resolve(listResponse<ProdutoPorTipoDTO>([]))
    await flushPromises()

    expect(progressBar().exists()).toBe(false)
    expect(text()).toContain('Nenhum produto encontrado para este tipo.')
    expect(wrapper!.findComponent({ name: 'Bar' }).exists()).toBe(false)
  })

  it('shows the empty-type message when the report of the type fails', async () => {
    reportsApi.gerarRelatorioProdutosPorTipo.mockRejectedValue(new Error('Network Error'))
    await mountView()

    await selectType('Eletrônicos')

    expect(text()).toContain('Nenhum produto encontrado para este tipo.')
    expect(progressBar().exists()).toBe(false)
    expect(console.error).toHaveBeenCalledWith('Erro ao carregar relatório:', 'Error: Network Error')
  })

  it('does not ask for a report when the selection is cleared', async () => {
    await mountView()

    // O v-select não tem botão de limpar; o valor vazio chega pelo update:modelValue do componente
    await wrapper!.findComponent({ name: 'VSelect' }).setValue(null)
    await flushPromises()

    expect(reportsApi.gerarRelatorioProdutosPorTipo).not.toHaveBeenCalled()
    expect(text()).not.toContain('Nenhum produto encontrado para este tipo.')
  })
})
