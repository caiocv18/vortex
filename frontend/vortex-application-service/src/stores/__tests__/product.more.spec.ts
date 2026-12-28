import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { produtosApi, type ProdutoDTO } from '@/api'
import { useProductStore } from '@/stores/product'
import { httpError, okResponse, pagedResponse } from '@/__tests__/pagedResponses'

// Caminhos de erro e de corrida da store de produtos; os caminhos felizes estão em product.spec.ts
vi.mock('@/api', () => ({
  produtosApi: {
    findAllProdutos: vi.fn(),
    findProdutoById: vi.fn(),
    createProduto: vi.fn(),
    updateProduto: vi.fn(),
    deleteProduto: vi.fn(),
  },
}))

const api = vi.mocked(produtosApi)

const produto = (id: number): ProdutoDTO => ({
  id,
  descricao: `Produto ${id}`,
  valorFornecedor: 10,
  quantidadeEmEstoque: 5,
  tipoProdutoId: 1,
})

describe('product store (errors and races)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('ignores the failure of an older search that arrives after the latest one', async () => {
    let failFirst: (reason: Error) => void = () => undefined
    api.findAllProdutos
      .mockReturnValueOnce(new Promise((_, reject) => { failFirst = reject }))
      .mockResolvedValueOnce(pagedResponse([produto(2)], { totalElements: 1 }))
    const store = useProductStore()

    const first = store.fetchProducts({ q: 'n' })
    await store.fetchProducts({ q: 'note' })
    failFirst(new Error('Network Error'))
    await first

    expect(store.error).toBeNull()
    expect(store.items.map(p => p.id)).toEqual([2])
    expect(store.loading).toBe(false)
  })

  it('leaves loading on while the latest search is still pending, even if an older one ends', async () => {
    let answerLatest: (value: Awaited<ReturnType<typeof produtosApi.findAllProdutos>>) => void = () => undefined
    api.findAllProdutos
      .mockResolvedValueOnce(pagedResponse([produto(1)]))
      .mockReturnValueOnce(new Promise(resolve => { answerLatest = resolve }))
    const store = useProductStore()

    const first = store.fetchProducts({ q: 'a' })
    const latest = store.fetchProducts({ q: 'ab' })
    await first

    expect(store.loading).toBe(true)
    expect(store.items).toEqual([])

    answerLatest(pagedResponse([produto(3)]))
    await latest
    expect(store.loading).toBe(false)
    expect(store.items.map(p => p.id)).toEqual([3])
  })

  // O erro do axios leva a requisição, com o access token no cabeçalho
  it('logs only the text of a failed list or search, never the error itself', async () => {
    api.findAllProdutos.mockRejectedValue(httpError(503, 'fora do ar'))
    const store = useProductStore()

    await store.fetchProducts()
    await store.searchProducts('note')

    const logged = ['Erro ao buscar produtos:', 'AxiosError: Request failed with status code 503']
    expect(vi.mocked(console.error).mock.calls).toEqual([logged, logged])
  })

  it('rethrows a failed create without reloading, and does not take it for a failed list', async () => {
    api.createProduto.mockRejectedValue(new Error('Request failed with status code 400'))
    const store = useProductStore()

    await expect(store.createProduct(produto(0))).rejects.toThrow('status code 400')

    expect(store.error).toBeNull()
    expect(store.loading).toBe(false)
    expect(api.findAllProdutos).not.toHaveBeenCalled()
  })

  it('rethrows a failed update without reloading, and does not take it for a failed list', async () => {
    api.updateProduto.mockRejectedValue(new Error('Request failed with status code 404'))
    const store = useProductStore()

    await expect(store.updateProduct(9, produto(9))).rejects.toThrow('status code 404')

    expect(api.updateProduto).toHaveBeenCalledWith(9, produto(9))
    expect(store.error).toBeNull()
    expect(store.loading).toBe(false)
    expect(api.findAllProdutos).not.toHaveBeenCalled()
  })

  it('returns one product by id', async () => {
    api.findProdutoById.mockResolvedValue(okResponse(produto(7)))
    const store = useProductStore()

    await expect(store.getProductById(7)).resolves.toEqual(produto(7))
    expect(api.findProdutoById).toHaveBeenCalledWith(7)
    expect(store.error).toBeNull()
  })

  it('rethrows when the product by id fails', async () => {
    api.findProdutoById.mockRejectedValue(new Error('Request failed with status code 404'))
    const store = useProductStore()

    await expect(store.getProductById(7)).rejects.toThrow('status code 404')
    expect(store.error).toBeNull()
  })
})
