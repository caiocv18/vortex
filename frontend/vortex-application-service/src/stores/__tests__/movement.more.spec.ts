import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { movimentosApi, type MovimentoEstoque } from '@/api'
import { useMovementStore } from '@/stores/movement'
import { httpError, pagedResponse } from '@/__tests__/pagedResponses'

// Caminhos de erro e de corrida da store de movimentos; os caminhos felizes estão em movement.spec.ts
vi.mock('@/api', () => ({
  movimentosApi: {
    findAllMovimentos: vi.fn(),
    createMovimento: vi.fn(),
    updateMovimento: vi.fn(),
    deleteMovimento: vi.fn(),
  },
}))

const api = vi.mocked(movimentosApi)

const movimento = (id: number): MovimentoEstoque => ({
  id,
  produtoId: 1,
  produtoDescricao: 'Notebook',
  tipoMovimentacao: 'ENTRADA',
  quantidadeMovimentada: 2,
})

type FindAllResponse = Awaited<ReturnType<typeof movimentosApi.findAllMovimentos>>

describe('movement store (errors and races)', () => {
  beforeEach(() => {
    setActivePinia(createPinia())
    vi.resetAllMocks()
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    vi.restoreAllMocks()
  })

  it('keeps only the answer of the latest search when an older one arrives later', async () => {
    let answerFirst: (value: FindAllResponse) => void = () => undefined
    api.findAllMovimentos
      .mockReturnValueOnce(new Promise(resolve => { answerFirst = resolve }))
      .mockResolvedValueOnce(pagedResponse([movimento(2)], { totalElements: 1 }))
    const store = useMovementStore()

    const first = store.fetchMovements({ q: 'n' })
    await store.fetchMovements({ q: 'note' })
    answerFirst(pagedResponse([movimento(1), movimento(3)], { totalElements: 2 }))
    await first

    expect(store.items.map(m => m.id)).toEqual([2])
    expect(store.totalItems).toBe(1)
    expect(store.loading).toBe(false)
  })

  it('ignores the failure of an older search and keeps loading on for the pending latest one', async () => {
    let failFirst: (reason: Error) => void = () => undefined
    let answerLatest: (value: FindAllResponse) => void = () => undefined
    api.findAllMovimentos
      .mockReturnValueOnce(new Promise((_, reject) => { failFirst = reject }))
      .mockReturnValueOnce(new Promise(resolve => { answerLatest = resolve }))
    const store = useMovementStore()

    const first = store.fetchMovements({ tipo: 'SAIDA' })
    const latest = store.fetchMovements({ tipo: 'ENTRADA' })
    failFirst(new Error('Network Error'))
    await first

    expect(store.error).toBeNull()
    expect(store.loading).toBe(true)

    answerLatest(pagedResponse([movimento(4)]))
    await latest
    expect(store.loading).toBe(false)
    expect(store.items.map(m => m.id)).toEqual([4])
  })

  // O erro do axios leva a requisição, com o access token no cabeçalho
  it('logs only the text of a failed list, never the error itself', async () => {
    api.findAllMovimentos.mockRejectedValue(httpError(503, 'fora do ar'))
    const store = useMovementStore()

    await store.fetchMovements()

    expect(vi.mocked(console.error).mock.calls).toEqual([
      ['Erro ao buscar movimentos:', 'AxiosError: Request failed with status code 503'],
    ])
  })

  it('rethrows a failed create without reloading, and does not take it for a failed list', async () => {
    api.createMovimento.mockRejectedValue(new Error('Request failed with status code 400'))
    const store = useMovementStore()

    await expect(store.createMovement(movimento(0))).rejects.toThrow('status code 400')

    expect(store.error).toBeNull()
    expect(store.loading).toBe(false)
    expect(api.findAllMovimentos).not.toHaveBeenCalled()
  })

  it('rethrows a failed update without reloading, and does not take it for a failed list', async () => {
    api.updateMovimento.mockRejectedValue(new Error('Request failed with status code 409'))
    const store = useMovementStore()

    await expect(store.updateMovement(3, movimento(3))).rejects.toThrow('status code 409')

    expect(api.updateMovimento).toHaveBeenCalledWith(3, movimento(3))
    expect(store.error).toBeNull()
    expect(store.loading).toBe(false)
    expect(api.findAllMovimentos).not.toHaveBeenCalled()
  })

  it('rethrows a failed delete without reloading, and does not take it for a failed list', async () => {
    api.deleteMovimento.mockRejectedValue(new Error('Request failed with status code 500'))
    const store = useMovementStore()

    await expect(store.deleteMovement(3)).rejects.toThrow('status code 500')

    expect(api.deleteMovimento).toHaveBeenCalledWith(3)
    expect(store.error).toBeNull()
    expect(store.loading).toBe(false)
    expect(api.findAllMovimentos).not.toHaveBeenCalled()
  })
})
