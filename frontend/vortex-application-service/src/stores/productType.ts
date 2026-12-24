import { defineStore } from 'pinia'
import { tiposProdutoApi, type TipoProdutoDTO } from '@/api'
import type { AxiosError } from 'axios'
import { ignoreAlreadyGone } from '@/utils/apiError'

interface ProductTypeState {
  productTypes: TipoProdutoDTO[]
  loading: boolean
  // Por que a última busca da lista falhou. Falha de gravação não entra aqui: quem gravou a recebe e a mostra no diálogo
  error: string | null
}

// Só a resposta da última busca vale: a falha de uma antiga não põe o aviso de lista velha sobre a lista nova
let latestFetch = 0

export const useProductTypeStore = defineStore('productType', {
  state: (): ProductTypeState => ({
    productTypes: [],
    loading: false,
    error: null
  }),

  actions: {
    async fetchProductTypes() {
      console.log('fetchProductTypes: iniciando busca...')
      const request = ++latestFetch
      this.loading = true
      try {
        console.log('fetchProductTypes: chamando API...')
        const response = await tiposProdutoApi.findAllTiposProduto()
        console.log('fetchProductTypes: resposta recebida:', response)
        if (request !== latestFetch) return
        this.productTypes = Array.isArray(response.data) ? response.data : [response.data]
        this.error = null
        console.log('fetchProductTypes: tipos de produto carregados:', this.productTypes)
      } catch (error) {
        if (request !== latestFetch) return
        const axiosError = error as AxiosError
        this.error = axiosError.message
        console.error('fetchProductTypes: erro ao buscar tipos de produto:', error)
        console.error('fetchProductTypes: detalhes do erro:', {
          message: axiosError.message,
          response: axiosError.response,
          request: axiosError.request,
          config: axiosError.config
        })
      } finally {
        if (request === latestFetch) this.loading = false
      }
    },

    async createProductType(productType: TipoProdutoDTO) {
      this.loading = true
      try {
        const response = await tiposProdutoApi.createTipoProduto(productType)
        this.productTypes.push(response.data)
        return response.data
      } finally {
        this.loading = false
      }
    },

    async updateProductType(id: number, productType: TipoProdutoDTO) {
      this.loading = true
      try {
        const response = await tiposProdutoApi.updateTipoProduto(id, productType)
        const index = this.productTypes.findIndex(pt => pt.id === id)
        if (index !== -1) {
          this.productTypes[index] = response.data
        }
        return response.data
      } finally {
        this.loading = false
      }
    },

    async deleteProductType(id: number) {
      this.loading = true
      try {
        await tiposProdutoApi.deleteTipoProduto(id).catch(ignoreAlreadyGone)
        this.productTypes = this.productTypes.filter(pt => pt.id !== id)
      } finally {
        this.loading = false
      }
    },

    async getProductTypeById(id: number) {
      const response = await tiposProdutoApi.findTipoProdutoById(id)
      return response.data
    }
  }
})
 