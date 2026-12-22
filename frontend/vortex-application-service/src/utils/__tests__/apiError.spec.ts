import { describe, it, expect } from 'vitest'
import { AxiosError } from 'axios'
import { refusalMessage } from '@/utils/apiError'
import { httpError } from '@/__tests__/pagedResponses'

const GENERIC = 'Texto genérico da tela'

describe('refusalMessage', () => {
  it('shows the reason the backend gives for a conflict', () => {
    expect(refusalMessage(httpError(409, { message: 'Produto em uso' }), GENERIC)).toBe('Produto em uso')
  })

  it.each([
    ['a 500 with the exception text', httpError(500, { message: 'Erro interno: coluna senha_hash' })],
    ['a 400', httpError(400, { message: 'Erro de validação' })],
    ['a 403', httpError(403, { message: 'Access Denied' })],
    ['a 404', httpError(404, { message: "TipoProduto não encontrado com id: '9'" })],
    ['a conflict without a message', httpError(409, {})],
    ['a conflict without a body', httpError(409, undefined)],
    ['no response at all', new AxiosError('Network Error', AxiosError.ERR_NETWORK)],
    ['an error that is not from axios', new Error('quebrou')],
  ])('is generic for %s', (_, error) => {
    expect(refusalMessage(error, GENERIC)).toBe(GENERIC)
  })
})
