import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, DOMWrapper, type VueWrapper } from '@vue/test-utils'
import { AxiosError } from 'axios'
import { createPinia } from 'pinia'
import { createVuetify } from 'vuetify'
import { VDataTableServer, VSelect, VTextField } from 'vuetify/components'
import { produtosApi, tiposProdutoApi, type ProdutoDTO, type TipoProdutoDTO } from '@/api'
import ProductsView from '@/views/ProductsView.vue'
import { useProductStore } from '@/stores/product'
import { httpError, okResponse, pagedResponse, pendingRequest } from '@/__tests__/pagedResponses'

// Linhas, diálogos de criação, edição e exclusão da tela de produtos. Só o cliente da API é trocado;
// os diálogos vão por teleport para o body, por isso os cliques neles vão pelo document.
vi.mock('@/api', () => ({
  produtosApi: {
    findAllProdutos: vi.fn(),
    findProdutoById: vi.fn(),
    createProduto: vi.fn(),
    updateProduto: vi.fn(),
    deleteProduto: vi.fn(),
  },
  tiposProdutoApi: {
    findAllTiposProduto: vi.fn(),
  },
}))

const api = vi.mocked(produtosApi)
const typesApi = vi.mocked(tiposProdutoApi)

// O cliente gerado tipa a lista de tipos como um objeto só; a store aceita os dois formatos
const tipo: TipoProdutoDTO = { id: 1, nome: 'Eletrônicos' }

const completo: ProdutoDTO = {
  id: 1,
  descricao: 'Notebook',
  valorFornecedor: 2500,
  tipoProdutoId: 1,
  quantidadeEmEstoque: 12,
}

// Sem descrição, valor, tipo e estoque: cada coluna e o formulário caem no valor padrão
const vazio = { id: 2 } as ProdutoDTO

// Tipo que não está na lista de tipos
const tipoDesconhecido: ProdutoDTO = {
  id: 3,
  descricao: 'Cadeira',
  valorFornecedor: 300,
  tipoProdutoId: 99,
  quantidadeEmEstoque: 4,
}

let wrapper: VueWrapper | undefined

async function mountView() {
  wrapper = mount(ProductsView, {
    global: { plugins: [createPinia(), createVuetify()] },
  })
  await flushPromises()
  return wrapper
}

const rows = () => wrapper!.findAll('tbody tr')
const cells = (row: number) => rows()[row]!.findAll('td').map(td => td.text())
const rowButton = (row: number, index: number) => rows()[row]!.findAll('button')[index]!
// Diálogo aberto (o v-dialog fica no body); o último aberto é o de cima
const openDialog = () => {
  const contents = document.body.querySelectorAll<HTMLElement>('.v-overlay--active .v-card')
  return contents[contents.length - 1]!
}
const dialogButton = (label: string) =>
  [...openDialog().querySelectorAll<HTMLButtonElement>('button')].find(b => b.textContent!.trim() === label)!
const dialogAlert = () => openDialog().querySelector('.v-alert')!.textContent!.trim()
const dialogAlerts = () =>
  [...openDialog().querySelectorAll('.v-alert')].map(alert => alert.textContent!.trim())
const lostAnswer = () => new AxiosError('timeout of 30000ms exceeded', AxiosError.ECONNABORTED)
const DELETE_RULE =
  'Esta ação não pode ser desfeita. Um produto com movimentos de estoque não pode ser excluído.'
const dialogInput = (label: string) => {
  const field = [...openDialog().querySelectorAll('.v-field')].find(f => f.querySelector('label')!.textContent!.includes(label))!
  return new DOMWrapper(field.querySelector<HTMLInputElement>('input')!)
}

// A validação do vee-validate passa por um debounce de alguns ms: o relógio falso o faz andar sem esperar
async function click(el: HTMLElement) {
  el.click()
  await vi.advanceTimersByTimeAsync(50)
  await flushPromises()
}

// Formulário novo pronto para enviar
async function fillNewProduct() {
  await click(wrapper!.findAll('.v-card-title button').find(b => b.text() === 'Novo Produto')!.element as HTMLElement)
  await dialogInput('Descrição').setValue('Monitor')
  await dialogInput('Valor').setValue('899.9')
  // O footer da tabela também tem um v-select (itens por página): o do formulário é o do rótulo
  await wrapper!.findAllComponents(VSelect).find(s => s.props('label') === 'Tipo de Produto')!.setValue(1)
}

describe('ProductsView rows and dialogs', () => {
  beforeEach(() => {
    vi.resetAllMocks()
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout'] })
    // O v-dialog posiciona o overlay pelo visualViewport, que o jsdom não tem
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
    api.findAllProdutos.mockResolvedValue(pagedResponse([completo, vazio, tipoDesconhecido]))
    typesApi.findAllTiposProduto.mockResolvedValue(okResponse(tipo))
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    vi.useRealTimers()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('shows the type name, the price and the stock chip, with defaults for missing data', async () => {
    await mountView()

    expect(cells(0)).toEqual(['1', 'Notebook', 'Eletrônicos', expect.stringContaining('2.500,00'), '12', ''])
    expect(cells(1)).toEqual(['2', '', 'N/A', expect.stringContaining('0,00'), '0', ''])
    expect(cells(1)[3]).toBe('R$ 0,00')
    // Tipo 99 não está na lista: o nome cai em N/A
    expect(cells(2)[2]).toBe('N/A')
    // Estoque abaixo de 10 fica vermelho; 10 ou mais, verde
    expect(rows()[0]!.find('.v-chip').classes()).toContain('text-success')
    expect(rows()[1]!.find('.v-chip').classes()).toContain('text-error')
    expect(rows()[2]!.find('.v-chip').classes()).toContain('text-error')
  })

  it('creates a product from the Novo Produto dialog and reloads the page', async () => {
    api.createProduto.mockResolvedValue(okResponse({ ...completo, id: 50 }, 201))
    await mountView()

    await click(wrapper!.findAll('.v-card-title button').find(b => b.text() === 'Novo Produto')!.element as HTMLElement)
    expect(openDialog().textContent).toContain('Novo Produto')
    expect(openDialog().textContent).not.toContain('Estoque atual')

    await dialogInput('Descrição').setValue('Monitor')
    await dialogInput('Valor').setValue('899.9')
    // O footer da tabela também tem um v-select (itens por página): o do formulário é o do rótulo
    await wrapper!.findAllComponents(VSelect).find(s => s.props('label') === 'Tipo de Produto')!.setValue(1)
    await click(dialogButton('Criar'))

    expect(api.createProduto).toHaveBeenCalledExactlyOnceWith({ descricao: 'Monitor', valorFornecedor: 899.9, tipoProdutoId: 1 })
    expect(api.findAllProdutos).toHaveBeenCalledTimes(2)
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
  })

  // A gravação deu certo e só a lista falhou: o diálogo fecha, e a página antiga não pode passar por atual
  it('warns that the page is old when it could not be reloaded after a save, and reloads it on request', async () => {
    api.createProduto.mockResolvedValue(okResponse({ ...completo, id: 50 }, 201))
    await mountView()
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
    await fillNewProduct()
    api.findAllProdutos.mockRejectedValueOnce(lostAnswer())

    await click(dialogButton('Criar'))
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
    expect(rows()).toHaveLength(3)
    expect(wrapper!.find('.v-alert').text()).toContain('Não foi possível carregar a lista')

    // Enquanto a lista não chega, o que está na tela continua velho, e o botão guarda o foco
    const reload = pendingRequest<ReturnType<typeof pagedResponse<ProdutoDTO>>>()
    api.findAllProdutos.mockReturnValueOnce(reload.promise)
    await click(wrapper!.find('.v-alert button').element as HTMLElement)
    expect(wrapper!.find('.v-alert').exists()).toBe(true)
    expect(wrapper!.find<HTMLButtonElement>('.v-alert button').element.tabIndex).toBe(0)

    reload.resolve(pagedResponse([completo]))
    await flushPromises()
    expect(rows()).toHaveLength(1)
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
  })

  // Sem os tipos o nome vira N/A e o formulário não tem o que escolher
  it('warns when only the types could not be loaded, and reloads just them', async () => {
    typesApi.findAllTiposProduto.mockRejectedValueOnce(lostAnswer())
    await mountView()
    expect(cells(0)).toContain('N/A')
    expect(wrapper!.find('.v-alert').text()).toContain('Não foi possível carregar a lista')

    await click(wrapper!.find('.v-alert button').element as HTMLElement)

    expect(cells(0)).toContain('Eletrônicos')
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
    expect(api.findAllProdutos).toHaveBeenCalledTimes(1)
  })

  it('does not take a refused save for a failed list', async () => {
    api.createProduto.mockRejectedValue(httpError(409, { message: 'Recusado' }))
    await mountView()
    await fillNewProduct()

    await click(dialogButton('Criar'))

    expect(dialogAlerts()).toEqual(['Recusado'])
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
  })

  // O Enter de um campo aciona o botão de envio do formulário, e o jsdom não simula essa parte: a prova dela é o e2e
  it('has a submit button tied to the form, which lies outside of it', async () => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    expect(dialogButton('Salvar').type).toBe('submit')
    expect(dialogButton('Salvar').form).toBe(openDialog().querySelector('form'))
  })

  it('does not create a product while the form is invalid', async () => {
    await mountView()
    await click(wrapper!.findAll('.v-card-title button').find(b => b.text() === 'Novo Produto')!.element as HTMLElement)

    await click(dialogButton('Criar'))

    expect(api.createProduto).not.toHaveBeenCalled()
    expect(openDialog().textContent).toContain('Descrição é obrigatória')
  })

  it('opens the edit dialog filled with the product and saves it without the stock, which only movements change', async () => {
    api.updateProduto.mockResolvedValue(okResponse({ ...completo, descricao: 'Notebook Pro' }))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    expect(openDialog().textContent).toContain('Editar Produto')
    expect(openDialog().textContent).toContain('Estoque atual: 12 unidades')
    expect(dialogInput('Descrição').element.value).toBe('Notebook')
    expect(dialogInput('Valor').element.value).toBe('2500')

    await dialogInput('Descrição').setValue('Notebook Pro')
    await click(dialogButton('Salvar'))

    expect(api.updateProduto).toHaveBeenCalledExactlyOnceWith(1, {
      id: 1,
      descricao: 'Notebook Pro',
      valorFornecedor: 2500,
      tipoProdutoId: 1,
    })
    expect(api.createProduto).not.toHaveBeenCalled()
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
  })

  it('fills the edit form with defaults for a product without data and shows zero stock', async () => {
    await mountView()

    await click(rowButton(1, 0).element as HTMLElement)

    expect(openDialog().textContent).toContain('Estoque atual: 0 unidades')
    expect(dialogInput('Descrição').element.value).toBe('')
    expect(dialogInput('Valor').element.value).toBe('0')
  })

  it('creates instead of updating when the edited product has no id', async () => {
    api.findAllProdutos.mockResolvedValue(pagedResponse<ProdutoDTO>([{ ...completo, id: undefined }]))
    api.createProduto.mockResolvedValue(okResponse({ ...completo, id: 60 }, 201))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))

    expect(api.updateProduto).not.toHaveBeenCalled()
    expect(api.createProduto).toHaveBeenCalledExactlyOnceWith({ descricao: 'Notebook', valorFornecedor: 2500, tipoProdutoId: 1 })
  })

  it('keeps the dialog open and says the save failed, without its internal detail, until the next opening', async () => {
    api.updateProduto.mockRejectedValue(httpError(500, { message: 'Erro interno: coluna senha_hash' }))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    expect(dialogAlerts()).toEqual(['Estoque atual: 12 unidades'])
    await click(dialogButton('Salvar'))

    expect(api.updateProduto).toHaveBeenCalledOnce()
    expect(console.error).toHaveBeenCalledWith('Erro ao salvar produto:', 'AxiosError: Request failed with status code 500')
    expect(openDialog().textContent).toContain('Editar Produto')
    expect(dialogAlerts()).toEqual(['Estoque atual: 12 unidades', 'Não foi possível salvar o produto.'])

    await click(dialogButton('Cancelar'))
    await click(rowButton(2, 0).element as HTMLElement)
    expect(dialogAlerts()).toEqual(['Estoque atual: 4 unidades'])
  })

  // Dizer que não salvou faria a pessoa gravar de novo: o servidor pode ter gravado e a resposta se perdido
  it('does not deny a save that got no answer, and only takes another after reloading the list', async () => {
    const reload = pendingRequest<ReturnType<typeof pagedResponse<ProdutoDTO>>>()
    api.createProduto.mockRejectedValue(lostAnswer())
    await mountView()
    await fillNewProduct()
    api.findAllProdutos.mockReturnValue(reload.promise)

    await click(dialogButton('Criar'))
    await click(dialogButton('Criar'))
    expect(api.createProduto).toHaveBeenCalledOnce()

    reload.resolve(pagedResponse([completo]))
    await flushPromises()
    expect(rows()).toHaveLength(1)
    expect(dialogAlerts()).toEqual([
      'O servidor não respondeu. O produto pode ter sido gravado: procure por ele antes de tentar de novo.',
    ])

    // A mesma queda costuma derrubar a recarga, e aí a lista atrás do diálogo não prova nada
    api.findAllProdutos.mockRejectedValue(lostAnswer())
    await click(dialogButton('Criar'))
    expect(dialogAlerts()).toEqual([
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'O produto pode ter sido gravado: recarregue a lista e procure por ele antes de tentar de novo.',
    ])
  })

  // O botão em carregamento só bloqueia o mouse: o Enter repetido chega ao clique, como o click() daqui
  it('sends one save and does not close until its answer arrives', async () => {
    const request = pendingRequest<ReturnType<typeof okResponse<ProdutoDTO>>>()
    api.updateProduto.mockReturnValue(request.promise)
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    await click(dialogButton('Salvar'))
    await click(dialogButton('Salvar'))
    await click(dialogButton('Cancelar'))
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()

    expect(api.updateProduto).toHaveBeenCalledOnce()
    expect(openDialog().textContent).toContain('Editar Produto')
    // Focado e fora da ordem do Tab, o botão deixaria o próximo Tab levar o foco para fora do diálogo
    expect(dialogButton('Salvar').tabIndex).toBe(0)

    request.resolve(okResponse(completo))
    await flushPromises()
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
  })

  it('clears the failure while it tries to save again', async () => {
    const retry = pendingRequest<ReturnType<typeof okResponse<ProdutoDTO>>>()
    api.updateProduto.mockRejectedValueOnce(httpError(500, {})).mockReturnValueOnce(retry.promise)
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))
    expect(dialogAlerts()).toHaveLength(2)

    await click(dialogButton('Salvar'))
    expect(dialogAlerts()).toEqual(['Estoque atual: 12 unidades'])

    retry.reject(httpError(500, {}))
    await flushPromises()
    expect(dialogAlerts()).toHaveLength(2)
  })

  it('stays usable while only the list is loading', async () => {
    api.updateProduto.mockResolvedValue(okResponse(completo))
    await mountView()
    useProductStore().loading = true

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Cancelar'))
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))
    expect(api.updateProduto).toHaveBeenCalledOnce()
  })

  it.each([
    ['', 'Valor do fornecedor é obrigatório'],
    ['0', 'Valor deve ser positivo'],
    ['10.505', 'Valor deve ter no máximo 2 casas decimais'],
  ])('refuses %j as a price', async (valor, motivo) => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    await dialogInput('Valor').setValue(valor)
    await click(dialogButton('Salvar'))

    expect(openDialog().textContent).toContain(motivo)
    expect(api.updateProduto).not.toHaveBeenCalled()
  })

  it('takes a description as long as the column and refuses one more character', async () => {
    api.updateProduto.mockResolvedValue(okResponse(completo))
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    await dialogInput('Descrição').setValue('x'.repeat(256))
    await click(dialogButton('Salvar'))
    expect(api.updateProduto).not.toHaveBeenCalled()
    expect(openDialog().textContent).toContain('Descrição deve ter no máximo 255 caracteres')

    await dialogInput('Descrição').setValue('x'.repeat(255))
    await click(dialogButton('Salvar'))
    expect(api.updateProduto).toHaveBeenCalledOnce()
  })

  it('closes the edit dialog on Cancelar without saving, and opens a clean form next', async () => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    await click(dialogButton('Cancelar'))

    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
    expect(api.updateProduto).not.toHaveBeenCalled()

    await click(wrapper!.findAll('.v-card-title button').find(b => b.text() === 'Novo Produto')!.element as HTMLElement)
    expect(dialogInput('Descrição').element.value).toBe('')
  })

  it('closes both dialogs with Escape', async () => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)
    expect(openDialog().textContent).toContain('Editar Produto')

    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()

    await click(rowButton(0, 1).element as HTMLElement)
    expect(openDialog().textContent).toContain('Confirmar Exclusão')

    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
    expect(api.updateProduto).not.toHaveBeenCalled()
    expect(api.deleteProduto).not.toHaveBeenCalled()
  })

  it('asks for confirmation and deletes the product', async () => {
    api.deleteProduto.mockResolvedValue(okResponse(undefined, 204))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    expect(openDialog().textContent).toContain('Tem certeza que deseja excluir o produto "Notebook"?')

    await click(dialogButton('Excluir'))

    expect(api.deleteProduto).toHaveBeenCalledExactlyOnceWith(1)
    expect(api.findAllProdutos).toHaveBeenCalledTimes(2)
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
  })

  // A resposta da primeira exclusão se perdeu, ou outra pessoa excluiu antes
  it('takes a product that is already gone as deleted, and reloads the page', async () => {
    api.deleteProduto.mockRejectedValue(httpError(404, { message: 'não encontrado', errorCode: 'RESOURCE_NOT_FOUND' }))
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)
    api.findAllProdutos.mockResolvedValue(pagedResponse([vazio]))

    await click(dialogButton('Excluir'))

    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
    expect(rows()).toHaveLength(1)
  })

  it('keeps the confirmation open and shows why a product with movements is not deleted', async () => {
    const reason = 'Não é possível excluir um produto que possui movimentos de estoque associados'
    api.deleteProduto.mockRejectedValue(httpError(409, { message: reason }))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    expect(dialogAlert()).toBe(DELETE_RULE)

    await click(dialogButton('Excluir'))

    expect(console.error).toHaveBeenCalledWith('Erro ao excluir produto:', 'AxiosError: Request failed with status code 409')
    expect(openDialog().textContent).toContain('Confirmar Exclusão')
    expect(dialogAlert()).toBe(reason)
  })

  it('hides the internal detail of an unexpected failure and forgets it on the next confirmation', async () => {
    api.deleteProduto.mockRejectedValue(httpError(500, { message: 'Erro interno: coluna senha_hash' }))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe('Não foi possível concluir a exclusão.')

    await click(dialogButton('Cancelar'))
    await click(rowButton(2, 1).element as HTMLElement)
    expect(openDialog().textContent).toContain('"Cadeira"')
    expect(dialogAlert()).toBe(DELETE_RULE)
  })

  it('does not deny a delete that got no answer, and reloads the list behind it', async () => {
    api.deleteProduto.mockRejectedValue(lostAnswer())
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)
    api.findAllProdutos.mockResolvedValue(pagedResponse([vazio]))

    await click(dialogButton('Excluir'))
    expect(rows()).toHaveLength(1)
    expect(dialogAlert()).toBe(
      'O servidor não respondeu. O produto pode ter sido excluído: confira a lista antes de tentar de novo.',
    )

    api.findAllProdutos.mockRejectedValue(lostAnswer())
    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe(
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'O produto pode ter sido excluído: recarregue a lista e confira a lista antes de tentar de novo.',
    )
  })

  // O botão em carregamento só bloqueia o mouse: o Enter repetido chega ao clique, como o click() daqui
  it('sends one delete and does not close until its answer arrives', async () => {
    const request = pendingRequest<ReturnType<typeof okResponse<void>>>()
    api.deleteProduto.mockReturnValue(request.promise)
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)

    await click(dialogButton('Excluir'))
    await click(dialogButton('Excluir'))
    await click(dialogButton('Cancelar'))
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await flushPromises()

    expect(api.deleteProduto).toHaveBeenCalledExactlyOnceWith(1)
    expect(openDialog().textContent).toContain('"Notebook"')
    expect(dialogButton('Excluir').tabIndex).toBe(0)

    request.resolve(okResponse(undefined, 204))
    await flushPromises()
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
  })

  it('clears the refusal while it tries again', async () => {
    const retry = pendingRequest<ReturnType<typeof okResponse<void>>>()
    api.deleteProduto
      .mockRejectedValueOnce(httpError(409, { message: 'Produto em uso' }))
      .mockReturnValueOnce(retry.promise)
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe('Produto em uso')

    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe(DELETE_RULE)

    retry.reject(httpError(409, { message: 'Produto em uso' }))
    await flushPromises()
    expect(dialogAlert()).toBe('Produto em uso')
  })

  it('does nothing on Excluir for a product without id', async () => {
    api.findAllProdutos.mockResolvedValue(pagedResponse([{ descricao: 'Sem id' } as ProdutoDTO]))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))

    expect(api.deleteProduto).not.toHaveBeenCalled()
    expect(openDialog().textContent).toContain('"Sem id"')
  })

  it('closes the confirmation on Cancelar without deleting', async () => {
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)

    await click(dialogButton('Cancelar'))

    expect(api.deleteProduto).not.toHaveBeenCalled()
    expect(document.body.querySelector('.v-overlay--active')).toBeNull()
  })

  it('does not reload when the table re-emits the page the store went back to after a delete', async () => {
    api.findAllProdutos
      .mockResolvedValueOnce(pagedResponse([completo], { totalElements: 41 }))
      .mockResolvedValueOnce(pagedResponse([completo], { totalElements: 41, number: 1 }))
      .mockResolvedValueOnce(pagedResponse([completo], { totalElements: 41, number: 2 }))
      .mockResolvedValueOnce(pagedResponse<ProdutoDTO>([], { totalElements: 40, number: 2 }))
      .mockResolvedValueOnce(pagedResponse([completo], { totalElements: 40, number: 1 }))
    api.deleteProduto.mockResolvedValue(okResponse(undefined, 204))
    await mountView()
    const next = () => wrapper!.find('button[aria-label="Next page"]')
    await next().trigger('click')
    await flushPromises()
    await next().trigger('click')
    await flushPromises()
    expect(api.findAllProdutos).toHaveBeenLastCalledWith(undefined, 2, 20, undefined)

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))

    // Recarga da página 3, que ficou vazia, e volta para a página 2; nada mais sai
    expect(api.findAllProdutos).toHaveBeenCalledTimes(5)
    expect(api.findAllProdutos).toHaveBeenLastCalledWith(undefined, 1, 20, undefined)
    expect(wrapper!.find('.v-data-table-footer').text()).toContain('21-40 of 40')
  })

  it('treats options without search text and a cleared search field as no filter', async () => {
    await mountView()

    // Opções sem search (outra página) vão sem q
    wrapper!.findComponent(VDataTableServer).vm.$emit('update:options', { page: 2, itemsPerPage: 20, sortBy: [] })
    await flushPromises()
    expect(api.findAllProdutos).toHaveBeenLastCalledWith(undefined, 1, 20, undefined)

    // As mesmas opções da página já carregada (a tabela reemite quando a store muda a página) não buscam de novo
    wrapper!.findComponent(VDataTableServer).vm.$emit('update:options', { page: 2, itemsPerPage: 20, sortBy: [], search: '' })
    await flushPromises()
    expect(api.findAllProdutos).toHaveBeenCalledTimes(2)

    await wrapper!.find('.v-card-title input').setValue('note')
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(api.findAllProdutos).toHaveBeenLastCalledWith('note', 0, 20, undefined)

    // O campo limpo (null, como o clearable do Vuetify emite) volta para sem filtro
    wrapper!.findComponent(VTextField).vm.$emit('update:modelValue', null)
    await vi.advanceTimersByTimeAsync(300)
    await flushPromises()
    expect(api.findAllProdutos).toHaveBeenLastCalledWith(undefined, 0, 20, undefined)
  })
})
