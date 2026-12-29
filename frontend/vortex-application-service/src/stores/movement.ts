import { defineStore } from 'pinia'
import { movimentosApi, type FindAllMovimentosTipoEnum, type MovimentoEstoque } from '@/api'
import type { AxiosError } from 'axios'
import { ignoreAlreadyGone } from '@/utils/apiError'
import { DEFAULT_ITEMS_PER_PAGE, toApiPage, toQueryText, toSortParam, type SortItem } from './pagination'

// Página corrente da tela de movimentos, como a tabela a mostra (page começa em 1).
// q busca pela descrição do produto; tipo ausente traz entradas e saídas.
interface MovementState {
  items: MovimentoEstoque[]
  totalItems: number
  page: number
  itemsPerPage: number
  sortBy: SortItem[]
  q: string
  tipo: FindAllMovimentosTipoEnum | undefined
  loading: boolean
  // Por que a última busca da lista falhou. Falha de gravação não entra aqui: quem gravou a recebe e a mostra no diálogo
  error: string | null
}

export interface MovementPageOptions {
  page?: number
  itemsPerPage?: number
  sortBy?: SortItem[]
  q?: string
  // null volta para "todos" (undefined só mantém o filtro atual)
  tipo?: FindAllMovimentosTipoEnum | null
}

// Só a resposta da última busca entra na tela: digitando rápido, uma resposta atrasada não sobrescreve a nova
let latestFetch = 0

export const useMovementStore = defineStore('movement', {
  state: (): MovementState => ({
    items: [],
    totalItems: 0,
    page: 1,
    itemsPerPage: DEFAULT_ITEMS_PER_PAGE,
    sortBy: [],
    q: '',
    tipo: undefined,
    loading: false,
    error: null
  }),

  actions: {
    // Busca uma página no servidor; as opções omitidas mantêm as da página corrente
    async fetchMovements(options: MovementPageOptions = {}) {
      if (options.page !== undefined) this.page = options.page
      if (options.itemsPerPage !== undefined) this.itemsPerPage = options.itemsPerPage
      if (options.sortBy !== undefined) this.sortBy = options.sortBy
      if (options.q !== undefined) this.q = options.q
      if (options.tipo !== undefined) this.tipo = options.tipo ?? undefined

      const request = ++latestFetch
      this.loading = true
      try {
        const response = await movimentosApi.findAllMovimentos(
          toQueryText(this.q),
          this.tipo,
          toApiPage(this.page),
          this.itemsPerPage,
          toSortParam(this.sortBy)
        )
        if (request !== latestFetch) return
        this.items = response.data.content
        this.totalItems = response.data.page.totalElements
        this.error = null
      } catch (error) {
        if (request !== latestFetch) return
        this.error = (error as AxiosError).message
        // Só o texto: o erro do axios leva a requisição, com o token no cabeçalho
        console.error('Erro ao buscar movimentos:', String(error))
      } finally {
        if (request === latestFetch) this.loading = false
      }
    },

    // Depois de criar, a página corrente é recarregada do servidor: um push local quebraria a contagem.
    // Com a mesma idempotencyKey, uma nova tentativa recebe o movimento que a primeira gravou
    async createMovement(movement: MovimentoEstoque, idempotencyKey?: string) {
      this.loading = true
      try {
        const response = await movimentosApi.createMovimento(movement, idempotencyKey)
        await this.fetchMovements()
        return response.data
      } finally {
        this.loading = false
      }
    },

    async updateMovement(id: number, movement: MovimentoEstoque) {
      this.loading = true
      try {
        const response = await movimentosApi.updateMovimento(id, movement)
        await this.fetchMovements()
        return response.data
      } finally {
        this.loading = false
      }
    },

    // Se a exclusão esvaziou a última página, volta uma página
    async deleteMovement(id: number) {
      this.loading = true
      try {
        await movimentosApi.deleteMovimento(id).catch(ignoreAlreadyGone)
        await this.fetchMovements()
        if (this.items.length === 0 && this.page > 1) {
          await this.fetchMovements({ page: this.page - 1 })
        }
      } finally {
        this.loading = false
      }
    }
  }
})
