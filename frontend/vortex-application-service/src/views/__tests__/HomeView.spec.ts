import { inspect } from 'node:util'
import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { defineComponent, h } from 'vue'
import { createRouter, createMemoryHistory } from 'vue-router'
import { createVuetify } from 'vuetify'
import { AxiosError, type AxiosResponse } from 'axios'
import { tiposProdutoApi, type TipoProdutoDTO } from '@/api'
import HomeView from '@/views/HomeView.vue'
import { httpError, okResponse } from '@/__tests__/pagedResponses'

// A Home monta de verdade com Vuetify e um roteador em memória; só o cliente da API é trocado.
vi.mock('@/api', () => ({
  tiposProdutoApi: {
    findAllTiposProduto: vi.fn(),
  },
}))

const api = vi.mocked(tiposProdutoApi)

// O spec OpenAPI tipa a lista como um objeto só; o backend devolve um array
const listResponse = (list: TipoProdutoDTO[]) => okResponse(list) as unknown as AxiosResponse<TipoProdutoDTO>

const Page = defineComponent({ render: () => h('div', 'página') })

let wrapper: VueWrapper | undefined

async function mountHome() {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: ['/', '/product-types', '/products', '/movements', '/reports'].map((path) => ({ path, component: Page })),
  })
  await router.push('/')
  await router.isReady()
  wrapper = mount(HomeView, {
    global: { plugins: [router, createVuetify()] },
  })
  return wrapper
}

// Abre o painel de detalhes (o v-expansion-panel-text só renderiza depois de aberto)
async function openDetails() {
  await wrapper!.find('.v-expansion-panel-title').trigger('click')
  await flushPromises()
  return wrapper!.find('.v-expansion-panel-text pre').text()
}

describe('HomeView', () => {
  beforeEach(() => {
    vi.spyOn(console, 'log').mockImplementation(() => {})
    vi.spyOn(console, 'error').mockImplementation(() => {})
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    vi.restoreAllMocks()
    api.findAllTiposProduto.mockReset()
  })

  it('shows the loading state while the API test is running', async () => {
    api.findAllTiposProduto.mockReturnValue(new Promise(() => undefined))
    await mountHome()
    await flushPromises()

    expect(wrapper!.text()).toContain('Testando conexão...')
    expect(wrapper!.text()).not.toContain('Conexão com API bem-sucedida!')
  })

  it('tests the API on mount and shows the received product types', async () => {
    api.findAllTiposProduto.mockResolvedValue(listResponse([{ id: 1, nome: 'Eletrônicos' }, { id: 2, nome: 'Livros' }]))
    await mountHome()
    await flushPromises()

    expect(api.findAllTiposProduto).toHaveBeenCalledTimes(1)
    expect(wrapper!.text()).toContain('Conexão com API bem-sucedida!')
    expect(wrapper!.text()).toContain('Total de tipos de produto: 2')
    expect(wrapper!.text()).not.toContain('Testando conexão...')
    const details = await openDetails()
    expect(JSON.parse(details)).toEqual([{ id: 1, nome: 'Eletrônicos' }, { id: 2, nome: 'Livros' }])
  })

  it('wraps a single object answer in a list', async () => {
    api.findAllTiposProduto.mockResolvedValue(okResponse<TipoProdutoDTO>({ id: 7, nome: 'Único' }))
    await mountHome()
    await flushPromises()

    expect(wrapper!.text()).toContain('Total de tipos de produto: 1')
    expect(JSON.parse(await openDetails())).toEqual([{ id: 7, nome: 'Único' }])
  })

  // O painel aparece na tela: da resposta só o status e o corpo, porque ela leva a requisição, com o access token
  it('shows the message, code, status and body of an HTTP error, never the request', async () => {
    const failure = httpError(503, 'fora do ar')
    failure.response!.config.headers.Authorization = 'Bearer access-1'
    api.findAllTiposProduto.mockRejectedValue(failure)
    await mountHome()
    await flushPromises()

    expect(wrapper!.text()).toContain('Erro ao conectar com a API')
    expect(wrapper!.text()).toContain('Mensagem: Request failed with status code 503')
    expect(wrapper!.text()).toContain('Código: ERR_BAD_RESPONSE')
    expect(JSON.parse(await openDetails())).toEqual({
      message: 'Request failed with status code 503',
      code: 'ERR_BAD_RESPONSE',
      response: { status: 503, data: 'fora do ar' },
    })
    expect(wrapper!.html()).not.toContain('access-1')
  })

  it('shows the message and code of a request that got no answer', async () => {
    api.findAllTiposProduto.mockRejectedValue(new AxiosError('Network Error', AxiosError.ERR_NETWORK))
    await mountHome()
    await flushPromises()

    expect(JSON.parse(await openDetails())).toEqual({ message: 'Network Error', code: 'ERR_NETWORK' })
  })

  it('shows a plain error without a code', async () => {
    api.findAllTiposProduto.mockRejectedValue(new Error('quebrou'))
    await mountHome()
    await flushPromises()

    expect(wrapper!.text()).toContain('Mensagem: quebrou')
    expect(wrapper!.text()).not.toContain('ERR_')
    expect(JSON.parse(await openDetails())).toEqual({ message: 'quebrou' })
  })

  it('turns a thrown value that is not an Error into the message', async () => {
    api.findAllTiposProduto.mockRejectedValue('servidor fora')
    await mountHome()
    await flushPromises()

    expect(wrapper!.text()).toContain('Mensagem: servidor fora')
  })

  it('runs the test again from the button, clearing the previous error', async () => {
    api.findAllTiposProduto.mockRejectedValueOnce(new Error('quebrou'))
    api.findAllTiposProduto.mockResolvedValueOnce(listResponse([{ id: 1, nome: 'Eletrônicos' }]))
    await mountHome()
    await flushPromises()
    expect(wrapper!.text()).toContain('Erro ao conectar com a API')

    const button = wrapper!.findAll('button').find((b) => b.text().includes('Testar Novamente'))!
    await button.trigger('click')
    await flushPromises()

    expect(api.findAllTiposProduto).toHaveBeenCalledTimes(2)
    expect(wrapper!.text()).not.toContain('Erro ao conectar com a API')
    expect(wrapper!.text()).toContain('Total de tipos de produto: 1')
  })

  // A resposta e o erro do axios levam a requisição, com o access token no cabeçalho
  it('logs neither the answer nor the request, which carry the access token', async () => {
    const answer = listResponse([])
    answer.config.headers.Authorization = 'Bearer access-1'
    const failure = httpError(503, 'fora do ar')
    failure.config!.headers.Authorization = 'Bearer access-1'
    api.findAllTiposProduto.mockResolvedValueOnce(answer).mockRejectedValueOnce(failure)
    await mountHome()
    await flushPromises()

    await wrapper!.find('button').trigger('click')
    await flushPromises()

    expect(api.findAllTiposProduto).toHaveBeenCalledTimes(2)
    const printed = inspect([vi.mocked(console.log).mock.calls, vi.mocked(console.error).mock.calls], { depth: null })
    expect(printed).toContain('Request failed with status code 503')
    expect(printed).not.toContain('access-1')
  })

  it('links each section card to its page', async () => {
    api.findAllTiposProduto.mockResolvedValue(listResponse([]))
    await mountHome()
    await flushPromises()

    const links = wrapper!.findAll('a').map((a) => [a.text().replace(/\s+/g, ' ').trim(), a.attributes('href')])
    expect(links).toEqual([
      ['Acessar', '/product-types'],
      ['Acessar', '/products'],
      ['Acessar', '/movements'],
      ['Acessar', '/reports'],
    ])
    expect(wrapper!.text()).toContain('Tipos de Produto')
    expect(wrapper!.text()).toContain('Relatórios')
  })
})
