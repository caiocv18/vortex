import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, DOMWrapper, type VueWrapper } from '@vue/test-utils'
import { AxiosError } from 'axios'
import { createPinia } from 'pinia'
import { createVuetify } from 'vuetify'
import { VAutocomplete, VDataTableServer, VTextField } from 'vuetify/components'
import { movimentosApi, produtosApi, type MovimentoEstoque, type ProdutoDTO } from '@/api'
import MovementsView from '@/views/MovementsView.vue'
import { useMovementStore } from '@/stores/movement'
import { httpError, okResponse, pagedResponse, pendingRequest } from '@/__tests__/pagedResponses'

// Linhas, filtro, autocomplete de produto e diálogos de criação, edição e exclusão da tela de
// movimentos. Só o cliente da API é trocado; os diálogos vão por teleport para o body.
vi.mock('@/api', () => ({
  movimentosApi: {
    findAllMovimentos: vi.fn(),
    createMovimento: vi.fn(),
    updateMovimento: vi.fn(),
    deleteMovimento: vi.fn(),
  },
  produtosApi: {
    findAllProdutos: vi.fn(),
    findProdutoById: vi.fn(),
  },
}))

const api = vi.mocked(movimentosApi)
const productsApi = vi.mocked(produtosApi)

type ProductsResponse = Awaited<ReturnType<typeof produtosApi.findAllProdutos>>

const entrada: MovimentoEstoque = {
  id: 1,
  produtoId: 7,
  produtoDescricao: 'Notebook Dell',
  tipoMovimentacao: 'ENTRADA',
  quantidadeMovimentada: 2,
  dataMovimento: '2026-11-20T10:30:00',
}

const saida: MovimentoEstoque = {
  id: 2,
  produtoId: 8,
  produtoDescricao: 'Mouse',
  tipoMovimentacao: 'SAIDA',
  quantidadeMovimentada: 1,
  valorVenda: 67.5,
  dataMovimento: '2026-11-21T08:00:00',
}

// Sem descrição, data, valor de venda, produto, tipo e quantidade: cada coluna cai no padrão
const saidaSemDados = { id: 3, tipoMovimentacao: 'SAIDA' } as MovimentoEstoque

const notebook: ProdutoDTO = { id: 7, descricao: 'Notebook Dell', valorFornecedor: 100, tipoProdutoId: 1, quantidadeEmEstoque: 3 }
const mouse: ProdutoDTO = { id: 8, descricao: 'Mouse', valorFornecedor: 50, tipoProdutoId: 1, quantidadeEmEstoque: 9 }
// Sem preço e sem estoque: o aviso de saída mostra estoque 0 e nenhum valor de venda
const brinde = { id: 9, descricao: 'Brinde', tipoProdutoId: 1 } as ProdutoDTO

// As recusas como o backend as escreve, e o que o diálogo de exclusão diz enquanto não há recusa
const SHORTAGE = 'Estoque insuficiente para o produto ID 7. Disponível: 3, Solicitado: 10'
const ALREADY_USED = 'Esta entrada já foi usada. Quantidade da entrada: 2, em estoque: 0'
const DELETE_RULE = 'Esta ação não pode ser desfeita e o estoque será ajustado.'
const lostAnswer = () => new AxiosError('timeout of 30000ms exceeded', AxiosError.ECONNABORTED)
const stockRefusal = (message: string) => httpError(400, { message, errorCode: 'ESTOQUE_INSUFICIENTE' })
const anyKey = expect.stringMatching(/^[0-9a-f]{8}(-[0-9a-f]{4}){3}-[0-9a-f]{12}$/)

let wrapper: VueWrapper | undefined

async function mountView() {
  wrapper = mount(MovementsView, {
    global: { plugins: [createPinia(), createVuetify()] },
  })
  await flushPromises()
  return wrapper
}

const rows = () => wrapper!.findAll('tbody tr')
const cells = (row: number) => rows()[row]!.findAll('td').map(td => td.text())
const rowButton = (row: number, index: number) => rows()[row]!.findAll('button')[index]!
const toolbarButton = (label: string) => wrapper!.findAll('.v-card-title button').find(b => b.text() === label)!
const nextPageButton = () => wrapper!.find('button[aria-label="Next page"]')
const noActiveDialog = () => document.body.querySelector('.v-dialog.v-overlay--active') === null
const activeDialog = () => {
  const cards = document.body.querySelectorAll<HTMLElement>('.v-dialog.v-overlay--active .v-card')
  return cards[cards.length - 1]!
}
// Só o .v-alert: todo campo do Vuetify também tem role="alert"
const dialogAlerts = () => [...activeDialog().querySelectorAll('.v-alert')].map(a => a.textContent!.trim())
const dialogButton = (label: string) =>
  [...activeDialog().querySelectorAll<HTMLButtonElement>('button')].find(b => b.textContent!.trim() === label)!
const sentKeys = () => api.createMovimento.mock.calls.map(([, key]) => key)
const autocomplete = () => wrapper!.findComponent(VAutocomplete)
const autocompleteText = () => new DOMWrapper(activeDialog().querySelector<HTMLInputElement>('.v-autocomplete input:not([type="hidden"])')!)
const quantityInput = () => new DOMWrapper(activeDialog().querySelector<HTMLInputElement>('input[type="number"]')!)
const radio = (value: string) => activeDialog().querySelector<HTMLInputElement>(`input[type="radio"][value="${value}"]`)!

// A validação do vee-validate e a busca do autocomplete têm debounce: o relógio falso os faz andar sem esperar
async function settle(ms = 50) {
  await vi.advanceTimersByTimeAsync(ms)
  await flushPromises()
}

async function click(el: HTMLElement) {
  el.click()
  await settle()
}

// Abre o menu do autocomplete (as opções vão para um overlay no body) e devolve os itens
async function openProductMenu() {
  activeDialog().querySelector<HTMLElement>('.v-autocomplete .v-field')!.dispatchEvent(new MouseEvent('mousedown', { bubbles: true }))
  await settle()
  return [...document.body.querySelectorAll<HTMLElement>('.v-autocomplete__content .v-list-item')]
}

// Formulário novo pronto para enviar: entrada de 5 unidades do primeiro produto da lista
async function fillNewEntry() {
  await click(toolbarButton('Nova Movimentação').element as HTMLElement)
  await click((await openProductMenu())[0]!)
  await quantityInput().setValue('5')
}

describe('MovementsView rows, filters and dialogs', () => {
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
    // O menu do autocomplete mede o conteúdo por ResizeObserver, que o jsdom também não tem
    vi.stubGlobal(
      'ResizeObserver',
      class {
        observe = vi.fn()
        unobserve = vi.fn()
        disconnect = vi.fn()
      },
    )
    api.findAllMovimentos.mockResolvedValue(pagedResponse([entrada, saida, saidaSemDados]))
    productsApi.findAllProdutos.mockResolvedValue(pagedResponse([notebook, mouse, brinde]))
    productsApi.findProdutoById.mockResolvedValue(okResponse(notebook))
    vi.spyOn(console, 'log').mockImplementation(() => undefined)
    vi.spyOn(console, 'error').mockImplementation(() => undefined)
  })

  afterEach(() => {
    wrapper?.unmount()
    wrapper = undefined
    document.body.innerHTML = ''
    vi.useRealTimers()
    vi.restoreAllMocks()
    vi.unstubAllGlobals()
  })

  it('shows date, product, type and sale value, with defaults for missing data', async () => {
    await mountView()

    expect(cells(0)).toEqual(['1', new Date(entrada.dataMovimento!).toLocaleString('pt-BR'), 'Notebook Dell', expect.stringContaining('ENTRADA'), '2', '-', ''])
    // Só a saída tem valor de venda
    expect(cells(1)[5]).toContain('67,50')
    expect(cells(2)).toEqual(['3', 'N/A', 'N/A', expect.stringContaining('SAIDA'), '', 'N/A', ''])
    expect(rows()[0]!.find('.v-chip').classes()).toContain('text-success')
    expect(rows()[0]!.find('.v-chip .v-icon').classes()).toContain('mdi-arrow-down')
    expect(rows()[1]!.find('.v-chip').classes()).toContain('text-warning')
    expect(rows()[1]!.find('.v-chip .v-icon').classes()).toContain('mdi-arrow-up')
  })

  it('sends the search text after the debounce and drops it when the field is cleared', async () => {
    await mountView()

    await wrapper!.find('.v-card-title input').setValue(' dell ')
    await settle(300)
    expect(api.findAllMovimentos).toHaveBeenLastCalledWith('dell', undefined, 0, 20, undefined)

    // O campo limpo (null, como o clearable do Vuetify emite) volta para sem filtro
    wrapper!.findComponent(VTextField).vm.$emit('update:modelValue', null)
    await settle(300)
    expect(api.findAllMovimentos).toHaveBeenLastCalledWith(undefined, undefined, 0, 20, undefined)
  })

  it('reads options without search as no filter and ignores options equal to the loaded page', async () => {
    await mountView()
    const table = wrapper!.findComponent(VDataTableServer)

    table.vm.$emit('update:options', { page: 2, itemsPerPage: 20, sortBy: [] })
    await flushPromises()
    expect(api.findAllMovimentos).toHaveBeenLastCalledWith(undefined, undefined, 1, 20, undefined)

    // A tabela reemite as opções quando a store muda a página: se já são as carregadas, nada sai
    table.vm.$emit('update:options', { page: 2, itemsPerPage: 20, sortBy: [], search: '' })
    await flushPromises()
    expect(api.findAllMovimentos).toHaveBeenCalledTimes(2)
  })

  it('keeps the type filter when paging and drops it with Todos', async () => {
    api.findAllMovimentos.mockResolvedValue(pagedResponse([entrada], { totalElements: 45 }))
    await mountView()
    const filter = (label: string) => wrapper!.findAll('.v-btn-toggle button').find(b => b.text() === label)!

    await filter('Saídas').trigger('click')
    await flushPromises()
    expect(api.findAllMovimentos).toHaveBeenLastCalledWith(undefined, 'SAIDA', 0, 20, undefined)

    await nextPageButton().trigger('click')
    await flushPromises()
    expect(api.findAllMovimentos).toHaveBeenLastCalledWith(undefined, 'SAIDA', 1, 20, undefined)

    await filter('Todos').trigger('click')
    await flushPromises()
    expect(api.findAllMovimentos).toHaveBeenLastCalledWith(undefined, undefined, 0, 20, undefined)
  })

  it('creates an exit from the dialog, showing the stock and the sale price of the chosen product', async () => {
    api.createMovimento.mockResolvedValue(okResponse({ ...saida, id: 40 }, 201))
    await mountView()

    await click(toolbarButton('Nova Movimentação').element as HTMLElement)
    expect(activeDialog().textContent).toContain('Nova Movimentação')
    expect(productsApi.findAllProdutos).toHaveBeenCalledExactlyOnceWith(undefined, 0, 20)
    // Entrada é o tipo inicial
    expect(radio('ENTRADA').checked).toBe(true)

    const items = await openProductMenu()
    expect(items.map(i => i.textContent)).toEqual(['Notebook DellEstoque: 3', 'MouseEstoque: 9', 'BrindeEstoque: 0'])
    await click(items[1]!)
    // Escolher um item põe a descrição no campo, e isso não é uma busca nova
    await settle(300)
    expect(productsApi.findAllProdutos).toHaveBeenCalledTimes(1)
    expect(autocompleteText().element.value).toBe('Mouse')

    await click(radio('SAIDA'))
    expect(activeDialog().textContent).toContain('Estoque atual: 9 unidades')
    expect(activeDialog().textContent).toMatch(/Valor de venda será: R\$\s67,50/)

    await quantityInput().setValue('4')
    await click(dialogButton('Criar'))

    expect(api.createMovimento).toHaveBeenCalledExactlyOnceWith({ produtoId: 8, tipoMovimentacao: 'SAIDA', quantidadeMovimentada: 4 }, anyKey)
    expect(noActiveDialog()).toBe(true)
  })

  it('shows zero stock and no sale price for an exit of a product without them', async () => {
    await mountView()
    await click(toolbarButton('Nova Movimentação').element as HTMLElement)

    const items = await openProductMenu()
    await click(items[2]!)
    await click(radio('SAIDA'))

    expect(activeDialog().textContent).toContain('Estoque atual: 0 unidades')
    expect(activeDialog().textContent).not.toContain('Valor de venda')
  })

  // A gravação deu certo e só a lista falhou: quem não vê o movimento novo o lança de novo
  it('warns that the page is old when it could not be reloaded after a save, and reloads it on request', async () => {
    api.createMovimento.mockResolvedValue(okResponse(entrada, 201))
    await mountView()
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
    await fillNewEntry()
    api.findAllMovimentos.mockRejectedValueOnce(lostAnswer()).mockResolvedValue(pagedResponse([entrada]))

    await click(dialogButton('Criar'))
    expect(noActiveDialog()).toBe(true)
    expect(wrapper!.find('.v-alert').text()).toContain('Não foi possível carregar a lista')

    await click(wrapper!.find('.v-alert button').element as HTMLElement)
    expect(rows()).toHaveLength(1)
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
  })

  // O Enter de um campo aciona o botão de envio do formulário, e o jsdom não simula essa parte: a prova dela é o e2e
  it('has a submit button tied to the form, which lies outside of it', async () => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    expect(dialogButton('Salvar').type).toBe('submit')
    expect(dialogButton('Salvar').form).toBe(activeDialog().querySelector('form'))
  })

  it('does not create while the form is invalid', async () => {
    await mountView()
    await click(toolbarButton('Nova Movimentação').element as HTMLElement)

    await click(dialogButton('Criar'))

    expect(api.createMovimento).not.toHaveBeenCalled()
    expect(activeDialog().textContent).toContain('Produto é obrigatório')
  })

  it('edits a movement whose product is in the first page of the autocomplete and saves it', async () => {
    api.updateMovimento.mockResolvedValue(okResponse({ ...entrada, quantidadeMovimentada: 5 }))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    expect(activeDialog().textContent).toContain('Editar Movimentação')
    expect(autocompleteText().element.value).toBe('Notebook Dell')
    // O produto já veio na lista: ele não se repete
    expect(autocomplete().props('items')).toEqual([notebook, mouse, brinde])
    expect(quantityInput().element.value).toBe('2')

    await quantityInput().setValue('5')
    await click(dialogButton('Salvar'))

    expect(api.updateMovimento).toHaveBeenCalledExactlyOnceWith(1, { id: 1, produtoId: 7, tipoMovimentacao: 'ENTRADA', quantidadeMovimentada: 5 })
    expect(api.createMovimento).not.toHaveBeenCalled()
    expect(noActiveDialog()).toBe(true)
  })

  // A API não refaz o preço de uma venda já gravada, mesmo que o custo do produto tenha mudado desde então
  it('announces the recorded price when an exit is edited, and the current one when its product changes', async () => {
    productsApi.findProdutoById.mockResolvedValue(okResponse({ ...mouse, valorFornecedor: 20 }))
    await mountView()

    await click(rowButton(1, 0).element as HTMLElement)
    expect(activeDialog().textContent).toMatch(/Valor de venda continua: R\$\s67,50/)
    expect(activeDialog().textContent).not.toContain('Valor de venda será')

    await click((await openProductMenu())[0]!)
    expect(activeDialog().textContent).toMatch(/Valor de venda será: R\$\s135,00/)
    expect(activeDialog().textContent).not.toContain('Valor de venda continua')
  })

  it.each<[string, MovimentoEstoque]>([
    // A API grava entrada sem preço; um que esteja no banco não é de venda
    ['an entry that becomes an exit', { ...entrada, valorVenda: 9.99 }],
    // Sem preço, a API manda null, que o tipo gerado não prevê
    ['an exit without a recorded price', { ...saida, produtoId: 7, valorVenda: null as unknown as undefined }],
  ])('announces the price from the current cost for %s', async (_, movement) => {
    api.findAllMovimentos.mockResolvedValue(pagedResponse([movement]))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(radio('SAIDA'))

    expect(activeDialog().textContent).toMatch(/Valor de venda será: R\$\s135,00/)
    expect(activeDialog().textContent).not.toContain('Valor de venda continua')
  })

  it('fills the edit form with defaults for a movement without product, type or quantity', async () => {
    api.findAllMovimentos.mockResolvedValue(pagedResponse([{ id: 4 } as MovimentoEstoque]))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)

    expect(productsApi.findProdutoById).not.toHaveBeenCalled()
    expect(radio('ENTRADA').checked).toBe(true)
    expect(quantityInput().element.value).toBe('1')
    // Sem produto, o modelo do autocomplete fica em 0 (nenhum produto tem esse id)
    expect(activeDialog().querySelector<HTMLInputElement>('.v-autocomplete input[type="hidden"]')!.value).toBe('0')
  })

  it('still opens the edit dialog when the product of the movement cannot be loaded', async () => {
    productsApi.findProdutoById.mockRejectedValue(httpError(404, {}))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)

    expect(console.error).toHaveBeenCalledWith('Erro ao buscar o produto do movimento:', 'AxiosError: Request failed with status code 404')
    expect(activeDialog().textContent).toContain('Editar Movimentação')
    // O formulário é preenchido mesmo assim, com o produto e a quantidade do movimento
    expect(activeDialog().querySelector<HTMLInputElement>('.v-autocomplete input[type="hidden"]')!.value).toBe('7')
    expect(quantityInput().element.value).toBe('2')
    expect(productsApi.findAllProdutos).toHaveBeenCalledWith(undefined, 0, 20)

    // Sem o produto não se sabe o saldo, e um zero ali seria falso
    await click(radio('SAIDA'))
    expect(activeDialog().textContent).not.toContain('Estoque atual')
  })

  it.each([
    ['another movement', () => rowButton(1, 0).element as HTMLElement, 'Editar Movimentação'],
    ['a new movement', () => toolbarButton('Nova Movimentação').element as HTMLElement, 'Nova Movimentação'],
    ['the delete of another movement', () => rowButton(1, 1).element as HTMLElement, 'Confirmar Exclusão'],
  ])('drops the edit whose product answers after %s was opened', async (_, next, title) => {
    const late = pendingRequest<ReturnType<typeof okResponse<ProdutoDTO>>>()
    productsApi.findProdutoById.mockReturnValueOnce(late.promise).mockResolvedValueOnce(okResponse(mouse))
    await mountView()

    // A edição só abre depois de buscar o produto; até lá, a lista continua clicável
    await click(rowButton(0, 0).element as HTMLElement)
    expect(noActiveDialog()).toBe(true)
    await click(next())
    const opened = activeDialog().textContent

    late.resolve(okResponse(notebook))
    await settle()
    expect(activeDialog().textContent).toBe(opened)
    expect(opened).toContain(title)
    expect(document.body.querySelectorAll('.v-dialog.v-overlay--active')).toHaveLength(1)
  })

  it('also drops it when that product could not be loaded', async () => {
    const late = pendingRequest<ReturnType<typeof okResponse<ProdutoDTO>>>()
    productsApi.findProdutoById.mockReturnValueOnce(late.promise)
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(toolbarButton('Nova Movimentação').element as HTMLElement)
    late.reject(httpError(404, {}))
    await settle()

    expect(activeDialog().textContent).toContain('Nova Movimentação')
    expect(quantityInput().element.value).toBe('')
  })

  it('creates instead of updating when the edited movement has no id', async () => {
    api.findAllMovimentos.mockResolvedValue(pagedResponse<MovimentoEstoque>([{ ...entrada, id: undefined }]))
    api.createMovimento.mockResolvedValue(okResponse({ ...entrada, id: 41 }, 201))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))

    expect(api.updateMovimento).not.toHaveBeenCalled()
    expect(api.createMovimento).toHaveBeenCalledExactlyOnceWith({ produtoId: 7, tipoMovimentacao: 'ENTRADA', quantidadeMovimentada: 2 }, anyKey)
  })

  it('keeps the dialog open and shows that the stock is not enough, until the next opening', async () => {
    api.updateMovimento.mockRejectedValue(stockRefusal(SHORTAGE))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    expect(dialogAlerts()).toEqual([])
    await click(dialogButton('Salvar'))

    expect(api.updateMovimento).toHaveBeenCalledOnce()
    expect(console.error).toHaveBeenCalledWith('Erro ao salvar movimento:', 'AxiosError: Request failed with status code 400')
    expect(activeDialog().textContent).toContain('Editar Movimentação')
    expect(dialogAlerts()).toEqual([SHORTAGE])

    await click(dialogButton('Cancelar'))
    await click(rowButton(0, 0).element as HTMLElement)
    expect(dialogAlerts()).toEqual([])
  })

  it('says the save failed, without the internal detail of an unexpected failure', async () => {
    api.updateMovimento.mockRejectedValue(httpError(500, { message: 'Erro interno: coluna senha_hash' }))
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))

    expect(dialogAlerts()).toEqual(['Não foi possível salvar a movimentação.'])
  })

  // Dizer que não salvou faria a pessoa gravar de novo: o servidor pode ter gravado e a resposta se perdido
  it('does not deny a save that got no answer, and only takes another after reloading the list', async () => {
    const reload = pendingRequest<ReturnType<typeof pagedResponse<MovimentoEstoque>>>()
    api.createMovimento.mockRejectedValue(lostAnswer())
    await mountView()
    await fillNewEntry()
    api.findAllMovimentos.mockReturnValue(reload.promise)

    await click(dialogButton('Criar'))
    await click(dialogButton('Criar'))
    expect(api.createMovimento).toHaveBeenCalledOnce()

    reload.resolve(pagedResponse([entrada]))
    await settle()
    expect(rows()).toHaveLength(1)
    expect(dialogAlerts()).toEqual([
      'O servidor não respondeu. A movimentação pode ter sido gravada: procure por ela antes de tentar de novo.',
    ])

    // A mesma queda costuma derrubar a recarga, e aí a lista atrás do diálogo não prova nada
    api.findAllMovimentos.mockRejectedValue(lostAnswer())
    await click(dialogButton('Criar'))
    expect(dialogAlerts()).toEqual([
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'A movimentação pode ter sido gravada: recarregue a lista e procure por ela antes de tentar de novo.',
    ])
  })

  // A chave é o que deixa a API reconhecer a segunda tentativa: com outra, ela gravaria um segundo movimento
  it('tries again with the same key after no answer', async () => {
    api.createMovimento.mockRejectedValueOnce(lostAnswer()).mockResolvedValueOnce(okResponse(entrada, 201))
    await mountView()

    await fillNewEntry()
    await click(dialogButton('Criar'))
    await click(dialogButton('Criar'))

    expect(noActiveDialog()).toBe(true)
    expect(sentKeys()).toEqual([anyKey, anyKey])
    expect(sentKeys()[1]).toBe(sentKeys()[0])
  })

  it('uses another key after a success and after closing without an answer', async () => {
    // Um movimento sem id abre preenchido e vai pelo caminho da criação
    api.findAllMovimentos.mockResolvedValue(pagedResponse<MovimentoEstoque>([{ ...entrada, id: undefined }]))
    api.createMovimento.mockResolvedValueOnce(okResponse(entrada, 201)).mockRejectedValue(lostAnswer())
    await mountView()

    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))
    expect(noActiveDialog()).toBe(true)
    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))
    await click(dialogButton('Cancelar'))
    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))

    expect(sentKeys()).toEqual([anyKey, anyKey, anyKey])
    expect(new Set(sentKeys()).size).toBe(3)
  })

  it('still creates, without a key, where the browser has no randomUUID', async () => {
    vi.stubGlobal('crypto', {})
    api.createMovimento.mockResolvedValue(okResponse(entrada, 201))
    await mountView()

    await fillNewEntry()
    await click(dialogButton('Criar'))

    expect(api.createMovimento).toHaveBeenCalledExactlyOnceWith(
      { produtoId: 7, tipoMovimentacao: 'ENTRADA', quantidadeMovimentada: 5 }, undefined)
    expect(noActiveDialog()).toBe(true)
  })

  // O botão em carregamento só bloqueia o mouse: o Enter repetido chega ao clique, como o click() daqui
  it('sends one movement and does not close until its answer arrives', async () => {
    const request = pendingRequest<ReturnType<typeof okResponse<MovimentoEstoque>>>()
    api.createMovimento.mockReturnValue(request.promise)
    await mountView()
    await fillNewEntry()

    await click(dialogButton('Criar'))
    await click(dialogButton('Criar'))
    await click(dialogButton('Cancelar'))
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await settle()

    expect(api.createMovimento).toHaveBeenCalledExactlyOnceWith({ produtoId: 7, tipoMovimentacao: 'ENTRADA', quantidadeMovimentada: 5 }, anyKey)
    expect(activeDialog().textContent).toContain('Nova Movimentação')
    // Focado e fora da ordem do Tab, o botão deixaria o próximo Tab levar o foco para fora do diálogo
    expect(dialogButton('Criar').tabIndex).toBe(0)

    request.resolve(okResponse(entrada, 201))
    await settle()
    expect(noActiveDialog()).toBe(true)

    // A trava solta com o sucesso: o próximo diálogo fecha
    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Cancelar'))
    expect(noActiveDialog()).toBe(true)
  })

  it('clears the refusal while it tries to save again', async () => {
    const retry = pendingRequest<ReturnType<typeof okResponse<MovimentoEstoque>>>()
    api.updateMovimento.mockRejectedValueOnce(stockRefusal(SHORTAGE)).mockReturnValueOnce(retry.promise)
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)
    await click(dialogButton('Salvar'))
    expect(dialogAlerts()).toEqual([SHORTAGE])

    await click(dialogButton('Salvar'))
    expect(dialogAlerts()).toEqual([])

    retry.reject(stockRefusal(SHORTAGE))
    await settle()
    expect(dialogAlerts()).toEqual([SHORTAGE])
  })

  it('stays usable while only the list is loading', async () => {
    api.updateMovimento.mockResolvedValue(okResponse(entrada))
    await mountView()
    useMovementStore().loading = true

    // Em carregamento, o botão não aceita o mouse, e o click() daqui não veria isso
    await click(rowButton(0, 1).element as HTMLElement)
    expect(dialogButton('Excluir').classList).not.toContain('v-btn--loading')
    await click(dialogButton('Cancelar'))
    expect(noActiveDialog()).toBe(true)

    await click(rowButton(0, 0).element as HTMLElement)
    expect(dialogButton('Salvar').classList).not.toContain('v-btn--loading')
    await click(dialogButton('Salvar'))
    expect(api.updateMovimento).toHaveBeenCalledOnce()
  })

  it.each([
    ['', 'Quantidade é obrigatória'],
    ['0', 'Quantidade deve ser positiva'],
    ['1.5', 'Quantidade deve ser um número inteiro'],
    ['2147483648', 'Quantidade deve ser no máximo 2.147.483.647'],
  ])('refuses %j as a quantity', async (quantity, reason) => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    await quantityInput().setValue(quantity)
    await click(dialogButton('Salvar'))

    expect(activeDialog().textContent).toContain(reason)
    expect(api.updateMovimento).not.toHaveBeenCalled()
  })

  it('takes the largest quantity the API reads', async () => {
    api.updateMovimento.mockResolvedValue(okResponse(entrada))
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    await quantityInput().setValue('2147483647')
    await click(dialogButton('Salvar'))

    expect(api.updateMovimento).toHaveBeenCalledExactlyOnceWith(1, expect.objectContaining({ quantidadeMovimentada: 2147483647 }))
  })

  it('closes the dialog on Cancelar without searching products again', async () => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)
    expect(productsApi.findAllProdutos).toHaveBeenCalledTimes(1)

    await click(dialogButton('Cancelar'))
    await settle(300)

    expect(noActiveDialog()).toBe(true)
    expect(api.updateMovimento).not.toHaveBeenCalled()
    // Com o diálogo fechado, o campo limpo não dispara busca de produtos
    expect(productsApi.findAllProdutos).toHaveBeenCalledTimes(1)
  })

  it('closes both dialogs with Escape', async () => {
    await mountView()
    await click(rowButton(0, 0).element as HTMLElement)

    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await settle()
    expect(noActiveDialog()).toBe(true)

    await click(rowButton(0, 1).element as HTMLElement)
    expect(activeDialog().textContent).toContain('Confirmar Exclusão')

    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await settle()
    expect(noActiveDialog()).toBe(true)
    expect(api.deleteMovimento).not.toHaveBeenCalled()
  })

  it('searches products after the debounce and keeps only the answer of the latest search', async () => {
    let answerFirst: (value: ProductsResponse) => void = () => undefined
    productsApi.findAllProdutos
      .mockReturnValueOnce(new Promise(resolve => { answerFirst = resolve }))
      .mockResolvedValueOnce(pagedResponse([mouse]))
    await mountView()

    await click(toolbarButton('Nova Movimentação').element as HTMLElement)
    expect(autocomplete().props('loading')).toBe(true)

    await autocompleteText().setValue('mou')
    await settle(299)
    expect(productsApi.findAllProdutos).toHaveBeenCalledTimes(1)
    await settle(1)
    expect(productsApi.findAllProdutos).toHaveBeenLastCalledWith('mou', 0, 20)
    expect(autocomplete().props('items')).toEqual([mouse])
    expect(autocomplete().props('loading')).toBe(false)

    // A primeira busca (texto vazio) responde depois: não sobrescreve a lista
    answerFirst(pagedResponse([notebook, brinde]))
    await flushPromises()
    expect(autocomplete().props('items')).toEqual([mouse])
    expect(autocomplete().props('loading')).toBe(false)
  })

  it('keeps loading on while the latest product search is pending, even if an older one ends', async () => {
    let answerFirst: (value: ProductsResponse) => void = () => undefined
    let answerLatest: (value: ProductsResponse) => void = () => undefined
    productsApi.findAllProdutos
      .mockReturnValueOnce(new Promise(resolve => { answerFirst = resolve }))
      .mockReturnValueOnce(new Promise(resolve => { answerLatest = resolve }))
    await mountView()

    await click(toolbarButton('Nova Movimentação').element as HTMLElement)
    await autocompleteText().setValue('mou')
    await settle(300)
    expect(productsApi.findAllProdutos).toHaveBeenLastCalledWith('mou', 0, 20)

    // A busca antiga (texto vazio) termina antes da última: nem a lista nem o loading mudam
    answerFirst(pagedResponse([notebook, brinde]))
    await flushPromises()
    expect(autocomplete().props('items')).toEqual([])
    expect(autocomplete().props('loading')).toBe(true)

    answerLatest(pagedResponse([mouse]))
    await flushPromises()
    expect(autocomplete().props('items')).toEqual([mouse])
    expect(autocomplete().props('loading')).toBe(false)
  })

  it('searches all products again when the autocomplete text is cleared to null', async () => {
    await mountView()
    await click(toolbarButton('Nova Movimentação').element as HTMLElement)

    autocomplete().vm.$emit('update:search', null)
    await settle(300)

    expect(productsApi.findAllProdutos).toHaveBeenCalledTimes(2)
    expect(productsApi.findAllProdutos).toHaveBeenLastCalledWith(undefined, 0, 20)
  })

  it('asks for confirmation and deletes the movement', async () => {
    api.deleteMovimento.mockResolvedValue(okResponse(undefined, 204))
    await mountView()

    await click(rowButton(1, 1).element as HTMLElement)
    expect(activeDialog().textContent).toContain('Tem certeza que deseja excluir esta movimentação?')

    await click(dialogButton('Excluir'))

    expect(api.deleteMovimento).toHaveBeenCalledExactlyOnceWith(2)
    expect(api.findAllMovimentos).toHaveBeenCalledTimes(2)
    expect(noActiveDialog()).toBe(true)
  })

  // A resposta da primeira exclusão se perdeu, ou outra pessoa excluiu antes
  it('takes a movement that is already gone as deleted, and reloads the page', async () => {
    api.deleteMovimento.mockRejectedValue(httpError(404, { message: 'não encontrado', errorCode: 'RESOURCE_NOT_FOUND' }))
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)
    api.findAllMovimentos.mockResolvedValue(pagedResponse([saida]))

    await click(dialogButton('Excluir'))

    expect(noActiveDialog()).toBe(true)
    expect(rows()).toHaveLength(1)
  })

  it('keeps the confirmation open and shows why an entry already used is not deleted', async () => {
    api.deleteMovimento.mockRejectedValue(stockRefusal(ALREADY_USED))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    expect(dialogAlerts()).toEqual([DELETE_RULE])
    await click(dialogButton('Excluir'))

    expect(console.error).toHaveBeenCalledWith('Erro ao excluir movimento:', 'AxiosError: Request failed with status code 400')
    expect(activeDialog().textContent).toContain('Confirmar Exclusão')
    expect(dialogAlerts()).toEqual([ALREADY_USED])
  })

  it('hides the internal detail of an unexpected failure and forgets it on the next confirmation', async () => {
    api.deleteMovimento.mockRejectedValue(httpError(500, { message: 'Erro interno: coluna senha_hash' }))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))
    expect(dialogAlerts()).toEqual(['Não foi possível concluir a exclusão.'])

    await click(dialogButton('Cancelar'))
    await click(rowButton(1, 1).element as HTMLElement)
    expect(dialogAlerts()).toEqual([DELETE_RULE])
  })

  it('does not deny a delete that got no answer, and reloads the list behind it', async () => {
    api.deleteMovimento.mockRejectedValue(lostAnswer())
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)
    api.findAllMovimentos.mockResolvedValue(pagedResponse([saida]))

    await click(dialogButton('Excluir'))
    expect(rows()).toHaveLength(1)
    expect(dialogAlerts()).toEqual([
      'O servidor não respondeu. A movimentação pode ter sido excluída: confira a lista antes de tentar de novo.',
    ])

    api.findAllMovimentos.mockRejectedValue(lostAnswer())
    await click(dialogButton('Excluir'))
    expect(dialogAlerts()).toEqual([
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'A movimentação pode ter sido excluída: recarregue a lista e confira a lista antes de tentar de novo.',
    ])
  })

  it('sends one delete and does not close until its answer arrives', async () => {
    const request = pendingRequest<ReturnType<typeof okResponse<void>>>()
    api.deleteMovimento.mockReturnValue(request.promise)
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)

    await click(dialogButton('Excluir'))
    await click(dialogButton('Excluir'))
    await click(dialogButton('Cancelar'))
    window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
    await settle()

    expect(api.deleteMovimento).toHaveBeenCalledExactlyOnceWith(1)
    expect(activeDialog().textContent).toContain('Confirmar Exclusão')
    expect(dialogButton('Excluir').tabIndex).toBe(0)

    request.resolve(okResponse(undefined, 204))
    await settle()
    expect(noActiveDialog()).toBe(true)

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Cancelar'))
    expect(noActiveDialog()).toBe(true)
  })

  it('clears the refusal while it tries to delete again', async () => {
    const retry = pendingRequest<ReturnType<typeof okResponse<void>>>()
    api.deleteMovimento.mockRejectedValueOnce(stockRefusal(ALREADY_USED)).mockReturnValueOnce(retry.promise)
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))
    expect(dialogAlerts()).toEqual([ALREADY_USED])

    await click(dialogButton('Excluir'))
    expect(dialogAlerts()).toEqual([DELETE_RULE])

    retry.reject(stockRefusal(ALREADY_USED))
    await settle()
    expect(dialogAlerts()).toEqual([ALREADY_USED])
  })

  it('does nothing on Excluir for a movement without id', async () => {
    api.findAllMovimentos.mockResolvedValue(pagedResponse<MovimentoEstoque>([{ ...entrada, id: undefined }]))
    await mountView()

    await click(rowButton(0, 1).element as HTMLElement)
    await click(dialogButton('Excluir'))

    expect(api.deleteMovimento).not.toHaveBeenCalled()
    expect(activeDialog().textContent).toContain('Confirmar Exclusão')
  })

  it('closes the confirmation on Cancelar without deleting', async () => {
    await mountView()
    await click(rowButton(0, 1).element as HTMLElement)

    await click(dialogButton('Cancelar'))

    expect(api.deleteMovimento).not.toHaveBeenCalled()
    expect(noActiveDialog()).toBe(true)
  })
})
