import { describe, it, expect, beforeEach, afterEach, vi } from 'vitest'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import { createPinia } from 'pinia'
import { createVuetify } from 'vuetify'
import { AxiosError, type AxiosResponse } from 'axios'
import { tiposProdutoApi, type TipoProdutoDTO } from '@/api'
import ProductTypesView from '@/views/ProductTypesView.vue'
import { httpError, okResponse, pendingRequest } from '@/__tests__/pagedResponses'
import { useProductTypeStore } from '@/stores/productType'

// A tela monta de verdade (store, v-data-table, vee-validate e os diálogos); só o cliente da API
// é trocado. Tudo vai pelo DOM, como o usuário faz.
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

const types = (): TipoProdutoDTO[] => [
  { id: 1, nome: 'Eletrônicos' },
  { id: 2, nome: 'Móveis' },
]

let wrapper: VueWrapper | undefined

// O backend devolve uma lista, mas o cliente gerado tipa findAllTiposProduto como um objeto só
// (a store aceita os dois formatos); por isso a resposta passa pelo cast
const listResponse = (list: TipoProdutoDTO[]) => okResponse(list) as unknown as AxiosResponse<TipoProdutoDTO>

async function mountView(list: TipoProdutoDTO[] = types()) {
  api.findAllTiposProduto.mockResolvedValue(listResponse(list))
  wrapper = mount(ProductTypesView, {
    global: { plugins: [createPinia(), createVuetify()] },
  })
  await flushPromises()
  return wrapper
}

const rows = () => wrapper!.findAll('tbody tr').map(tr => tr.text())
const searchInput = () => wrapper!.find('.v-card-title input')
// Linha i (0-based): primeiro botão edita, segundo exclui
const rowButtons = (i: number) => wrapper!.findAll('tbody tr')[i]!.findAll('button')

// Os diálogos vão por teleport para o body, fora do wrapper
const activeDialog = () => document.body.querySelector<HTMLElement>('.v-overlay--active .v-card')
const dialogButton = (label: string) =>
  Array.from(activeDialog()!.querySelectorAll<HTMLButtonElement>('button')).find(b => b.textContent?.trim() === label)!
const dialogInput = () => activeDialog()!.querySelector<HTMLInputElement>('input')!
const dialogAlert = () => activeDialog()!.querySelector('.v-alert')!.textContent!.trim()
const lostAnswer = () => new AxiosError('Network Error', AxiosError.ERR_NETWORK)
const DELETE_RULE =
  'Esta ação não pode ser desfeita. Um tipo com produtos associados não pode ser excluído.'

// O vee-validate valida com um debounce de 5 ms (setTimeout): o relógio falso anda esse tempo
async function settle() {
  await vi.advanceTimersByTimeAsync(10)
  await flushPromises()
}

async function click(el: HTMLElement) {
  el.click()
  await settle()
}

async function typeName(value: string) {
  const input = dialogInput()
  input.value = value
  input.dispatchEvent(new Event('input'))
  await settle()
}

// O Vuetify só marca o diálogo como o do topo da pilha num setTimeout depois de abrir
async function pressEscape() {
  await settle()
  window.dispatchEvent(new KeyboardEvent('keydown', { key: 'Escape' }))
  await settle()
}

describe('ProductTypesView', () => {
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

  it('lists the types the API returns when it mounts', async () => {
    await mountView()

    expect(api.findAllTiposProduto).toHaveBeenCalledOnce()
    expect(wrapper!.find('h1').text()).toBe('Tipos de Produto')
    expect(rows()).toHaveLength(2)
    expect(rows()[0]).toContain('Eletrônicos')
    expect(rows()[1]).toContain('Móveis')
  })

  it('warns when the list could not be loaded, and loads it on request', async () => {
    await mountView()
    expect(wrapper!.find('.v-alert').exists()).toBe(false)
    wrapper!.unmount()

    api.findAllTiposProduto.mockRejectedValueOnce(lostAnswer())
    wrapper = mount(ProductTypesView, { global: { plugins: [createPinia(), createVuetify()] } })
    await flushPromises()
    expect(wrapper.find('.v-alert').text()).toContain('Não foi possível carregar a lista')

    await click(wrapper.find('.v-alert button').element as HTMLElement)
    expect(rows()).toHaveLength(2)
    expect(wrapper.find('.v-alert').exists()).toBe(false)
  })

  it('filters the rows by name, ignoring case, and skips types without a name', async () => {
    // nome é obrigatório no contrato, mas a tela se protege de um registro sem ele
    await mountView([...types(), { id: 3 } as TipoProdutoDTO])
    expect(rows()).toHaveLength(3)

    await searchInput().setValue('MÓV')
    await flushPromises()

    expect(rows()).toHaveLength(1)
    expect(rows()[0]).toContain('Móveis')

    await searchInput().setValue('')
    await flushPromises()
    expect(rows()).toHaveLength(3)
  })

  it('searches the name only, not the id column', async () => {
    await mountView([{ id: 7, nome: 'Eletrônicos' }, { id: 8, nome: 'Tipo 7' }])

    await searchInput().setValue('7')
    await flushPromises()

    expect(rows()).toHaveLength(1)
    expect(rows()[0]).toContain('Tipo 7')
  })

  it('creates a type from the new dialog and closes it', async () => {
    api.createTipoProduto.mockResolvedValue(okResponse({ id: 9, nome: 'Livros' }, 201))
    await mountView()

    await wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo Tipo de Produto'))!.trigger('click')
    await flushPromises()
    expect(activeDialog()!.textContent).toContain('Novo Tipo de Produto')

    await typeName('Livros')
    await click(dialogButton('Criar'))

    expect(api.createTipoProduto).toHaveBeenCalledExactlyOnceWith({ nome: 'Livros' })
    expect(api.updateTipoProduto).not.toHaveBeenCalled()
    expect(rows().some(r => r.includes('Livros'))).toBe(true)
    expect(activeDialog()).toBeNull()
  })

  it('shows the validation message and does not call the API for a short name', async () => {
    await mountView()
    await wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo'))!.trigger('click')
    await flushPromises()

    await typeName('ab')
    await click(dialogButton('Criar'))

    expect(activeDialog()!.textContent).toContain('Nome deve ter pelo menos 3 caracteres')
    expect(api.createTipoProduto).not.toHaveBeenCalled()
  })

  it('submits the form on Enter', async () => {
    api.createTipoProduto.mockResolvedValue(okResponse({ id: 9, nome: 'Livros' }, 201))
    await mountView()
    await wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo'))!.trigger('click')
    await flushPromises()

    await typeName('Livros')
    activeDialog()!.querySelector('form')!.dispatchEvent(new Event('submit', { cancelable: true }))
    await settle()

    expect(api.createTipoProduto).toHaveBeenCalledExactlyOnceWith({ nome: 'Livros' })
  })

  it('edits a type with its name filled in and sends the update', async () => {
    api.updateTipoProduto.mockResolvedValue(okResponse({ id: 2, nome: 'Móveis planejados' }))
    await mountView()

    await rowButtons(1)[0]!.trigger('click')
    await flushPromises()

    expect(activeDialog()!.textContent).toContain('Editar Tipo de Produto')
    expect(dialogInput().value).toBe('Móveis')

    await typeName('Móveis planejados')
    await click(dialogButton('Salvar'))

    expect(api.updateTipoProduto).toHaveBeenCalledExactlyOnceWith(2, { id: 2, nome: 'Móveis planejados' })
    expect(api.createTipoProduto).not.toHaveBeenCalled()
    expect(rows()[1]).toContain('Móveis planejados')
    expect(activeDialog()).toBeNull()
  })

  it('creates instead of updating when the edited type has no id, and starts with an empty name when it has none', async () => {
    api.createTipoProduto.mockResolvedValue(okResponse({ id: 9, nome: 'Sem id' }, 201))
    await mountView([{} as TipoProdutoDTO])

    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()
    expect(activeDialog()!.textContent).toContain('Editar Tipo de Produto')
    expect(dialogInput().value).toBe('')

    await typeName('Sem id')
    await click(dialogButton('Salvar'))

    expect(api.updateTipoProduto).not.toHaveBeenCalled()
    expect(api.createTipoProduto).toHaveBeenCalledExactlyOnceWith({ nome: 'Sem id' })
  })

  it('keeps the dialog open and shows why a repeated name is not saved', async () => {
    const reason = "Já existe um tipo de produto com o nome 'Móveis'"
    api.createTipoProduto.mockRejectedValue(httpError(409, { message: reason }))
    await mountView()
    await wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo'))!.trigger('click')
    await flushPromises()

    await typeName('Móveis')
    await click(dialogButton('Criar'))

    expect(api.createTipoProduto).toHaveBeenCalledOnce()
    expect(console.error).toHaveBeenCalledWith('Erro ao salvar tipo de produto:', 'AxiosError: Request failed with status code 409')
    expect(activeDialog()!.textContent).toContain('Novo Tipo de Produto')
    expect(dialogAlert()).toBe(reason)
  })

  it('hides the internal detail of a failed save and forgets it on the next opening', async () => {
    api.updateTipoProduto.mockRejectedValue(httpError(500, { message: 'Erro interno: coluna senha_hash' }))
    await mountView()
    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()
    await click(dialogButton('Salvar'))
    expect(dialogAlert()).toBe('Não foi possível salvar o tipo de produto.')

    await click(dialogButton('Cancelar'))
    await rowButtons(1)[0]!.trigger('click')
    await flushPromises()
    expect(dialogInput().value).toBe('Móveis')
    expect(activeDialog()!.querySelector('.v-alert')).toBeNull()
  })

  // Dizer que não salvou faria a pessoa gravar de novo: o servidor pode ter gravado e a resposta se perdido
  it('does not deny a save that got no answer, and only takes another after reloading the list', async () => {
    const reload = pendingRequest<ReturnType<typeof listResponse>>()
    api.createTipoProduto.mockRejectedValue(lostAnswer())
    await mountView()
    await wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo'))!.trigger('click')
    await flushPromises()
    await typeName('Livros')
    api.findAllTiposProduto.mockReturnValue(reload.promise)

    await click(dialogButton('Criar'))
    await click(dialogButton('Criar'))
    expect(api.createTipoProduto).toHaveBeenCalledOnce()

    reload.resolve(listResponse([...types(), { id: 3, nome: 'Livros' }]))
    await flushPromises()
    expect(rows()).toHaveLength(3)
    expect(dialogAlert()).toBe(
      'O servidor não respondeu. O tipo de produto pode ter sido gravado: procure por ele antes de tentar de novo.',
    )

    // A mesma queda costuma derrubar a recarga, e aí a lista atrás do diálogo não prova nada
    api.findAllTiposProduto.mockRejectedValue(lostAnswer())
    await click(dialogButton('Criar'))
    expect(dialogAlert()).toBe(
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'O tipo de produto pode ter sido gravado: recarregue a lista e procure por ele antes de tentar de novo.',
    )
  })

  // Enter repetido no campo manda o formulário duas vezes, e o botão em carregamento só bloqueia o mouse
  it('sends one save and does not close until its answer arrives', async () => {
    const request = pendingRequest<ReturnType<typeof okResponse<TipoProdutoDTO>>>()
    api.updateTipoProduto.mockReturnValue(request.promise)
    await mountView()
    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()

    const form = activeDialog()!.querySelector('form')!
    form.dispatchEvent(new Event('submit', { cancelable: true }))
    form.dispatchEvent(new Event('submit', { cancelable: true }))
    await click(dialogButton('Salvar'))
    await click(dialogButton('Cancelar'))
    await pressEscape()

    expect(api.updateTipoProduto).toHaveBeenCalledOnce()
    expect(activeDialog()!.textContent).toContain('Editar Tipo de Produto')
    // Focado e fora da ordem do Tab, o botão deixaria o próximo Tab levar o foco para fora do diálogo
    expect(dialogButton('Salvar').tabIndex).toBe(0)

    request.resolve(okResponse({ id: 1, nome: 'Eletrônicos' }))
    await flushPromises()
    expect(activeDialog()).toBeNull()
  })

  it('clears the refusal while it tries to save again', async () => {
    const retry = pendingRequest<ReturnType<typeof okResponse<TipoProdutoDTO>>>()
    api.updateTipoProduto
      .mockRejectedValueOnce(httpError(409, { message: 'Nome repetido' }))
      .mockReturnValueOnce(retry.promise)
    await mountView()
    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()
    await click(dialogButton('Salvar'))
    expect(dialogAlert()).toBe('Nome repetido')

    await click(dialogButton('Salvar'))
    expect(activeDialog()!.querySelector('.v-alert')).toBeNull()

    retry.reject(httpError(409, { message: 'Nome repetido' }))
    await flushPromises()
    expect(dialogAlert()).toBe('Nome repetido')
  })

  it('stays usable while only the list is loading', async () => {
    api.createTipoProduto.mockResolvedValue(okResponse({ id: 9, nome: 'Livros' }, 201))
    await mountView()
    useProductTypeStore().loading = true
    const novo = wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo'))!

    await novo.trigger('click')
    await flushPromises()
    await click(dialogButton('Cancelar'))
    expect(activeDialog()).toBeNull()

    await novo.trigger('click')
    await flushPromises()
    await typeName('Livros')
    await click(dialogButton('Criar'))
    expect(api.createTipoProduto).toHaveBeenCalledOnce()
  })

  it('takes a name as long as the column and refuses one more character', async () => {
    api.updateTipoProduto.mockResolvedValue(okResponse({ id: 1, nome: 'x'.repeat(255) }))
    await mountView()
    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()

    await typeName('x'.repeat(256))
    await click(dialogButton('Salvar'))
    expect(api.updateTipoProduto).not.toHaveBeenCalled()
    expect(activeDialog()!.textContent).toContain('Nome deve ter no máximo 255 caracteres')

    await typeName('x'.repeat(255))
    await click(dialogButton('Salvar'))
    expect(api.updateTipoProduto).toHaveBeenCalledOnce()
  })

  it('closes the form dialog from Cancelar and from Escape', async () => {
    await mountView()
    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()
    expect(activeDialog()).not.toBeNull()

    await click(dialogButton('Cancelar'))
    expect(activeDialog()).toBeNull()

    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()
    expect(activeDialog()).not.toBeNull()

    await pressEscape()
    expect(activeDialog()).toBeNull()
    expect(api.updateTipoProduto).not.toHaveBeenCalled()
  })

  it('opens the new dialog empty after an edit closed by Escape', async () => {
    await mountView()
    await rowButtons(0)[0]!.trigger('click')
    await flushPromises()
    expect(dialogInput().value).toBe('Eletrônicos')

    // Escape fecha pelo v-model, sem passar pelo closeDialog: quem limpa é o openDialog
    await pressEscape()
    await wrapper!.findAll('.v-card-title button').find(b => b.text().includes('Novo'))!.trigger('click')
    await flushPromises()

    expect(activeDialog()!.textContent).toContain('Novo Tipo de Produto')
    expect(dialogInput().value).toBe('')
  })

  it('asks for confirmation with the name and deletes the type', async () => {
    api.deleteTipoProduto.mockResolvedValue(okResponse(undefined, 204))
    await mountView()

    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    expect(activeDialog()!.textContent).toContain('Tem certeza que deseja excluir o tipo de produto "Eletrônicos"?')

    await click(dialogButton('Excluir'))

    expect(api.deleteTipoProduto).toHaveBeenCalledExactlyOnceWith(1)
    expect(rows()).toHaveLength(1)
    expect(rows()[0]).toContain('Móveis')
    expect(activeDialog()).toBeNull()
  })

  // A resposta da primeira exclusão se perdeu, ou outra pessoa excluiu antes
  it('takes a type that is already gone as deleted', async () => {
    api.deleteTipoProduto.mockRejectedValue(httpError(404, { message: 'não encontrado', errorCode: 'RESOURCE_NOT_FOUND' }))
    await mountView()
    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()

    await click(dialogButton('Excluir'))

    expect(activeDialog()).toBeNull()
    expect(rows()).toHaveLength(1)
  })

  it('keeps the confirmation open and shows why a type with products is not deleted', async () => {
    const reason = 'Não é possível excluir um tipo de produto que possui produtos associados'
    api.deleteTipoProduto.mockRejectedValue(httpError(409, { message: reason }))
    await mountView()

    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    expect(dialogAlert()).toBe(DELETE_RULE)

    await click(dialogButton('Excluir'))

    expect(console.error).toHaveBeenCalledWith('Erro ao excluir tipo de produto:', 'AxiosError: Request failed with status code 409')
    expect(rows()).toHaveLength(2)
    expect(activeDialog()!.textContent).toContain('Confirmar Exclusão')
    expect(dialogAlert()).toBe(reason)
  })

  it('hides the internal detail of an unexpected failure and forgets it on the next confirmation', async () => {
    api.deleteTipoProduto.mockRejectedValue(httpError(500, { message: 'Erro interno: coluna senha_hash' }))
    await mountView()

    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe('Não foi possível concluir a exclusão.')

    await click(dialogButton('Cancelar'))
    await rowButtons(1)[1]!.trigger('click')
    await flushPromises()
    expect(activeDialog()!.textContent).toContain('"Móveis"')
    expect(dialogAlert()).toBe(DELETE_RULE)
  })

  it('does not deny a delete that got no answer, and reloads the list behind it', async () => {
    api.deleteTipoProduto.mockRejectedValue(lostAnswer())
    await mountView()
    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    api.findAllTiposProduto.mockResolvedValue(listResponse([{ id: 2, nome: 'Móveis' }]))

    await click(dialogButton('Excluir'))
    expect(rows()).toHaveLength(1)
    expect(dialogAlert()).toBe(
      'O servidor não respondeu. O tipo de produto pode ter sido excluído: confira a lista antes de tentar de novo.',
    )

    api.findAllTiposProduto.mockRejectedValue(lostAnswer())
    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe(
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'O tipo de produto pode ter sido excluído: recarregue a lista e confira a lista antes de tentar de novo.',
    )
  })

  // O botão em carregamento só bloqueia o mouse: o Enter repetido chega ao clique, como o click() daqui
  it('sends one delete and does not close until its answer arrives', async () => {
    const request = pendingRequest<ReturnType<typeof okResponse<void>>>()
    api.deleteTipoProduto.mockReturnValue(request.promise)
    await mountView()
    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()

    await click(dialogButton('Excluir'))
    await click(dialogButton('Excluir'))
    await click(dialogButton('Cancelar'))
    await pressEscape()

    expect(api.deleteTipoProduto).toHaveBeenCalledExactlyOnceWith(1)
    expect(activeDialog()!.textContent).toContain('"Eletrônicos"')
    expect(dialogButton('Excluir').tabIndex).toBe(0)

    request.resolve(okResponse(undefined, 204))
    await flushPromises()
    expect(activeDialog()).toBeNull()
    expect(rows()).toHaveLength(1)
  })

  it('clears the refusal while it tries again', async () => {
    const retry = pendingRequest<ReturnType<typeof okResponse<void>>>()
    api.deleteTipoProduto
      .mockRejectedValueOnce(httpError(409, { message: 'Tipo em uso' }))
      .mockReturnValueOnce(retry.promise)
    await mountView()
    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe('Tipo em uso')

    await click(dialogButton('Excluir'))
    expect(dialogAlert()).toBe(DELETE_RULE)

    retry.reject(httpError(409, { message: 'Tipo em uso' }))
    await flushPromises()
    expect(dialogAlert()).toBe('Tipo em uso')
  })

  it('does not call the API when the type to delete has no id', async () => {
    await mountView([{ nome: 'Sem id' }])

    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    await click(dialogButton('Excluir'))

    expect(api.deleteTipoProduto).not.toHaveBeenCalled()
    expect(activeDialog()!.textContent).toContain('Confirmar Exclusão')
  })

  it('closes the confirmation from Cancelar and from Escape without deleting', async () => {
    await mountView()

    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    await click(dialogButton('Cancelar'))
    expect(activeDialog()).toBeNull()

    await rowButtons(0)[1]!.trigger('click')
    await flushPromises()
    await pressEscape()
    expect(activeDialog()).toBeNull()
    expect(api.deleteTipoProduto).not.toHaveBeenCalled()
  })
})
