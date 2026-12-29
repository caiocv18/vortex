import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { relatoriosApi, type LucroPorProdutoDTO, type ProdutoPorTipoDTO } from '@/api'
import { useReportStore } from '@/stores/report'
import { httpError, okResponse } from '@/__tests__/pagedResponses'

// Só o cliente da API é trocado: a store roda de verdade
vi.mock('@/api', () => ({
  relatoriosApi: {
    gerarRelatorioProdutosPorTipo: vi.fn(),
    gerarRelatorioLucroPorProduto: vi.fn(),
  },
}))

const api = vi.mocked(relatoriosApi)

// O cliente gerado tipa a resposta como um DTO só, mas o backend devolve uma lista
const listResponse = <T>(items: T[]) => okResponse(items as unknown as T)

const porTipo = (id: number): ProdutoPorTipoDTO => ({
  id,
  descricao: `Produto ${id}`,
  quantidadeEmEstoque: 3,
  totalSaidas: 1,
})

describe('report store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('starts empty, with zero totals', () => {
    const store = useReportStore()

    expect(store.productsByType).toEqual([])
    expect(store.profitByProduct).toEqual([])
    expect(store.loading).toBe(false)
    expect(store.error).toBeNull()
    expect(store.totalRevenue).toBe(0)
    expect(store.totalProfit).toBe(0)
    expect(store.totalSoldUnits).toBe(0)
  })

  it('asks the API for the products of the type and keeps the list it returns', async () => {
    api.gerarRelatorioProdutosPorTipo.mockResolvedValue(listResponse([porTipo(1), porTipo(2)]))
    const store = useReportStore()
    store.error = 'old'

    const result = await store.fetchProductsByType(4)

    expect(api.gerarRelatorioProdutosPorTipo).toHaveBeenCalledExactlyOnceWith(4)
    expect(result.map(p => p.id)).toEqual([1, 2])
    expect(store.productsByType.map(p => p.id)).toEqual([1, 2])
    expect(store.loading).toBe(false)
    expect(store.error).toBeNull()
  })

  it('wraps a single product by type in a list', async () => {
    api.gerarRelatorioProdutosPorTipo.mockResolvedValue(okResponse(porTipo(9)))
    const store = useReportStore()

    await store.fetchProductsByType(1)

    expect(store.productsByType).toEqual([porTipo(9)])
  })

  it('is loading while the products by type are on the way', async () => {
    let resolve!: (value: ReturnType<typeof listResponse<ProdutoPorTipoDTO>>) => void
    api.gerarRelatorioProdutosPorTipo.mockReturnValue(new Promise(r => { resolve = r }))
    const store = useReportStore()

    const pending = store.fetchProductsByType(1)
    expect(store.loading).toBe(true)

    resolve(listResponse([]))
    await pending
    expect(store.loading).toBe(false)
  })

  // O log leva só o texto: o erro do axios leva a requisição, com o access token no cabeçalho
  it('keeps the error message and rethrows when the products by type fail', async () => {
    const failure = httpError(404, 'tipo inexistente')
    api.gerarRelatorioProdutosPorTipo.mockRejectedValue(failure)
    const store = useReportStore()
    store.error = 'old'

    await expect(store.fetchProductsByType(1)).rejects.toBe(failure)

    expect(store.error).toBe('Request failed with status code 404')
    expect(store.loading).toBe(false)
    expect(vi.mocked(console.error).mock.calls).toEqual([
      ['Erro ao buscar relatório de produtos por tipo:', 'AxiosError: Request failed with status code 404'],
    ])
  })

  it('loads the profit by product and sums revenue, profit and units, counting missing values as zero', async () => {
    const items: LucroPorProdutoDTO[] = [
      { id: 1, descricao: 'A', receitaTotal: 400, lucroTotal: 100, totalUnidadesVendidas: 4 },
      { id: 2, descricao: 'B', receitaTotal: 200.25, lucroTotal: 50.5, totalUnidadesVendidas: 1 },
      { id: 3, descricao: 'C' },
    ]
    api.gerarRelatorioLucroPorProduto.mockResolvedValue(listResponse(items))
    const store = useReportStore()
    store.error = 'old'

    const pending = store.fetchProfitByProduct()
    expect(store.loading).toBe(true)
    const result = await pending

    expect(api.gerarRelatorioLucroPorProduto).toHaveBeenCalledExactlyOnceWith()
    expect(result).toEqual(items)
    expect(store.totalRevenue).toBe(600.25)
    expect(store.totalProfit).toBe(150.5)
    expect(store.totalSoldUnits).toBe(5)
    expect(store.loading).toBe(false)
    expect(store.error).toBeNull()
  })

  it('wraps a single profit row in a list', async () => {
    const row: LucroPorProdutoDTO = { id: 1, descricao: 'A', lucroTotal: 10, totalUnidadesVendidas: 2 }
    api.gerarRelatorioLucroPorProduto.mockResolvedValue(okResponse(row))
    const store = useReportStore()

    await store.fetchProfitByProduct()

    expect(store.profitByProduct).toEqual([row])
  })

  it('keeps the error message and rethrows when the profit report fails', async () => {
    const failure = httpError(500, 'fora do ar')
    api.gerarRelatorioLucroPorProduto.mockRejectedValue(failure)
    const store = useReportStore()

    await expect(store.fetchProfitByProduct()).rejects.toBe(failure)

    expect(store.error).toBe('Request failed with status code 500')
    expect(store.loading).toBe(false)
    expect(store.profitByProduct).toEqual([])
    expect(vi.mocked(console.error).mock.calls).toEqual([
      ['Erro ao buscar relatório de lucro por produto:', 'AxiosError: Request failed with status code 500'],
    ])
  })
})
