import { inspect } from 'node:util'
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import type { AxiosResponse } from 'axios'
import { tiposProdutoApi, type TipoProdutoDTO } from '@/api'
import { useProductTypeStore } from '@/stores/productType'
import { httpError, okResponse } from '@/__tests__/pagedResponses'

// Só o cliente da API é trocado: a store roda de verdade
vi.mock('@/api', () => ({
  tiposProdutoApi: {
    findAllTiposProduto: vi.fn(),
    findTipoProdutoById: vi.fn(),
    createTipoProduto: vi.fn(),
    updateTipoProduto: vi.fn(),
    deleteTipoProduto: vi.fn(),
  },
}))

const api = vi.mocked(tiposProdutoApi)

const tipo = (id: number, nome = `Tipo ${id}`): TipoProdutoDTO => ({ id, nome })

// O backend devolve uma lista, mas o cliente gerado tipa findAllTiposProduto como um objeto só
// (a store aceita os dois formatos); por isso a resposta passa pelo cast
const listResponse = (list: TipoProdutoDTO[]) => okResponse(list) as unknown as AxiosResponse<TipoProdutoDTO>

async function storeWith(...types: TipoProdutoDTO[]) {
  api.findAllTiposProduto.mockResolvedValue(listResponse(types))
  const store = useProductTypeStore()
  await store.fetchProductTypes()
  return store
}

describe('productType store', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('keeps the list the API returns as an array', async () => {
    const store = await storeWith(tipo(1), tipo(2))

    expect(api.findAllTiposProduto).toHaveBeenCalledOnce()
    expect(store.productTypes.map(pt => pt.id)).toEqual([1, 2])
    expect(store.loading).toBe(false)
    expect(store.error).toBeNull()
  })

  it('wraps a single object answer in a list', async () => {
    api.findAllTiposProduto.mockResolvedValue(okResponse(tipo(3)))
    const store = useProductTypeStore()

    await store.fetchProductTypes()

    expect(store.productTypes).toEqual([tipo(3)])
  })

  it('keeps the error message and stops loading when the list fails', async () => {
    api.findAllTiposProduto.mockRejectedValue(new Error('Network Error'))
    const store = useProductTypeStore()

    await store.fetchProductTypes()

    expect(store.error).toBe('Network Error')
    expect(store.productTypes).toEqual([])
    expect(store.loading).toBe(false)
  })

  // A resposta e o erro do axios levam a requisição, com o access token no cabeçalho
  it('logs neither the answer nor the request, which carry the access token', async () => {
    const answer = listResponse([tipo(1)])
    answer.config.headers.Authorization = 'Bearer access-1'
    const failure = httpError(503, 'fora do ar')
    failure.config!.headers.Authorization = 'Bearer access-1'
    api.findAllTiposProduto.mockResolvedValueOnce(answer).mockRejectedValueOnce(failure)
    const store = useProductTypeStore()

    await store.fetchProductTypes()
    await store.fetchProductTypes()

    const printed = inspect([vi.mocked(console.log).mock.calls, vi.mocked(console.error).mock.calls], { depth: null })
    expect(printed).toContain('Request failed with status code 503')
    expect(printed).not.toContain('access-1')
  })

  it('forgets the failure of the list only when the list loads', async () => {
    const store = await storeWith(tipo(1))
    api.findAllTiposProduto.mockRejectedValueOnce(new Error('Network Error'))
    await store.fetchProductTypes()
    api.createTipoProduto.mockResolvedValue(okResponse(tipo(9, 'Novo'), 201))

    await store.createProductType({ nome: 'Novo' })
    expect(store.error).toBe('Network Error')

    await store.fetchProductTypes()
    expect(store.error).toBeNull()
  })

  // Uma busca pendurada numa tela falha por tempo esgotado depois de a tela seguinte já ter a lista
  it('ignores the answer and the failure of an older search', async () => {
    const answers: Array<{ resolve: (v: unknown) => void; reject: (e: unknown) => void }> = []
    const list = api.findAllTiposProduto as unknown as { mockImplementation: (f: () => Promise<unknown>) => void }
    list.mockImplementation(() => new Promise((resolve, reject) => answers.push({ resolve, reject })))
    const store = useProductTypeStore()
    const searches = [store.fetchProductTypes(), store.fetchProductTypes(), store.fetchProductTypes()]

    answers[0]!.reject(new Error('timeout'))
    answers[1]!.resolve(okResponse([tipo(1)]))
    await Promise.all(searches.slice(0, 2))
    expect(store.productTypes).toEqual([])
    expect(store.loading).toBe(true)

    answers[2]!.resolve(okResponse([tipo(2)]))
    await searches[2]
    expect(store.productTypes).toEqual([tipo(2)])
    expect(store.error).toBeNull()
    expect(store.loading).toBe(false)
  })

  it('appends the created type and returns it', async () => {
    const store = await storeWith(tipo(1))
    api.createTipoProduto.mockResolvedValue(okResponse(tipo(9, 'Novo'), 201))

    const created = await store.createProductType({ nome: 'Novo' })

    expect(api.createTipoProduto).toHaveBeenCalledExactlyOnceWith({ nome: 'Novo' })
    expect(created).toEqual(tipo(9, 'Novo'))
    expect(store.productTypes.map(pt => pt.id)).toEqual([1, 9])
    expect(store.loading).toBe(false)
  })

  it('rethrows a failed create, and does not take it for a failed list', async () => {
    const store = await storeWith(tipo(1))
    const failure = new Error('Bad Request')
    api.createTipoProduto.mockRejectedValue(failure)

    await expect(store.createProductType({ nome: 'X' })).rejects.toBe(failure)

    expect(store.error).toBeNull()
    expect(store.productTypes).toHaveLength(1)
    expect(store.loading).toBe(false)
  })

  it('replaces the updated type in the list', async () => {
    const store = await storeWith(tipo(1), tipo(2))
    api.updateTipoProduto.mockResolvedValue(okResponse(tipo(2, 'Renomeado')))

    const updated = await store.updateProductType(2, tipo(2, 'Renomeado'))

    expect(api.updateTipoProduto).toHaveBeenCalledExactlyOnceWith(2, tipo(2, 'Renomeado'))
    expect(updated).toEqual(tipo(2, 'Renomeado'))
    expect(store.productTypes).toEqual([tipo(1), tipo(2, 'Renomeado')])
    expect(store.loading).toBe(false)
  })

  it('leaves the list alone when the updated type is not in it', async () => {
    const store = await storeWith(tipo(1))
    api.updateTipoProduto.mockResolvedValue(okResponse(tipo(5, 'Fora')))

    const updated = await store.updateProductType(5, tipo(5, 'Fora'))

    expect(updated).toEqual(tipo(5, 'Fora'))
    expect(store.productTypes).toEqual([tipo(1)])
  })

  it('rethrows a failed update, and does not take it for a failed list', async () => {
    const store = await storeWith(tipo(1))
    const failure = new Error('Conflict')
    api.updateTipoProduto.mockRejectedValue(failure)

    await expect(store.updateProductType(1, tipo(1, 'Y'))).rejects.toBe(failure)

    expect(store.error).toBeNull()
    expect(store.productTypes).toEqual([tipo(1)])
    expect(store.loading).toBe(false)
  })

  it('removes the deleted type from the list', async () => {
    const store = await storeWith(tipo(1), tipo(2))
    api.deleteTipoProduto.mockResolvedValue(okResponse(undefined, 204))

    await store.deleteProductType(1)

    expect(api.deleteTipoProduto).toHaveBeenCalledExactlyOnceWith(1)
    expect(store.productTypes).toEqual([tipo(2)])
    expect(store.loading).toBe(false)
  })

  it('keeps the list and rethrows a failed delete, and does not take it for a failed list', async () => {
    const store = await storeWith(tipo(1))
    const failure = new Error('In use')
    api.deleteTipoProduto.mockRejectedValue(failure)

    await expect(store.deleteProductType(1)).rejects.toBe(failure)

    expect(store.error).toBeNull()
    expect(store.productTypes).toEqual([tipo(1)])
    expect(store.loading).toBe(false)
  })

  it.each([
    ['fetchProductTypes', () => api.findAllTiposProduto, (s: ReturnType<typeof useProductTypeStore>) => s.fetchProductTypes()],
    ['createProductType', () => api.createTipoProduto, (s: ReturnType<typeof useProductTypeStore>) => s.createProductType({ nome: 'N' })],
    ['updateProductType', () => api.updateTipoProduto, (s: ReturnType<typeof useProductTypeStore>) => s.updateProductType(1, tipo(1))],
    ['deleteProductType', () => api.deleteTipoProduto, (s: ReturnType<typeof useProductTypeStore>) => s.deleteProductType(1)],
  ] as const)('%s loads while the call is pending', async (_name, method, run) => {
    let resolve!: (value: unknown) => void
    ;(method() as unknown as { mockReturnValue: (v: unknown) => void }).mockReturnValue(
      new Promise(r => { resolve = r })
    )
    const store = useProductTypeStore()

    const pending = run(store)

    expect(store.loading).toBe(true)
    resolve(okResponse(tipo(1)))
    await pending
    expect(store.loading).toBe(false)
  })

  it('returns the type found by id', async () => {
    api.findTipoProdutoById.mockResolvedValue(okResponse(tipo(4)))
    const store = useProductTypeStore()

    await expect(store.getProductTypeById(4)).resolves.toEqual(tipo(4))
    expect(api.findTipoProdutoById).toHaveBeenCalledExactlyOnceWith(4)
    expect(store.error).toBeNull()
  })

  it('rethrows when the lookup by id fails', async () => {
    const failure = new Error('Not Found')
    api.findTipoProdutoById.mockRejectedValue(failure)
    const store = useProductTypeStore()

    await expect(store.getProductTypeById(4)).rejects.toBe(failure)
    expect(store.error).toBeNull()
  })
})
