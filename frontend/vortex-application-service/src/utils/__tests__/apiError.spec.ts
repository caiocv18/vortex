import { describe, it, expect } from 'vitest'
import { AxiosError } from 'axios'
import { gotNoAnswer, noAnswerMessage, refusalMessage } from '@/utils/apiError'
import { httpError } from '@/__tests__/pagedResponses'

const GENERIC = 'Texto genérico da tela'

describe('refusalMessage', () => {
  it('shows the reason the backend gives for a conflict', () => {
    expect(refusalMessage(httpError(409, { message: 'Produto em uso' }), GENERIC)).toBe('Produto em uso')
  })

  it.each([
    ['there is less stock than a movement asks for', 'ESTOQUE_INSUFICIENTE', 'Disponível: 3, Solicitado: 10'],
    ['the balance would pass its maximum', 'SALDO_ACIMA_DO_MAXIMO', 'Em estoque: 2147483647, a somar: 1'],
  ])('shows the numbers when %s', (_, errorCode, message) => {
    expect(refusalMessage(httpError(400, { message, errorCode }), GENERIC)).toBe(message)
  })

  it.each([
    ['a 500 with the exception text', httpError(500, { message: 'Erro interno: coluna senha_hash' })],
    ['any other 400', httpError(400, { message: 'Erro de validação', errorCode: 'VALIDATION_ERROR' })],
    ['a 400 without a code', httpError(400, { message: 'Bad Request' })],
    ['a 400 without a body', httpError(400, undefined)],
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

describe('gotNoAnswer', () => {
  it.each([
    ['a timeout', new AxiosError('timeout of 30000ms exceeded', AxiosError.ECONNABORTED), true],
    ['a lost connection', new AxiosError('Network Error', AxiosError.ERR_NETWORK), true],
    ['a proxy that lost the server', httpError(502, undefined), true],
    ['a proxy tired of waiting', httpError(504, undefined), true],
    ['a refusal', httpError(400, {}), false],
    ['a failure of the server', httpError(500, {}), false],
    ['an error that is not from axios', new Error('quebrou'), false],
  ])('for %s', (_, error, expected) => {
    expect(gotNoAnswer(error)).toBe(expected)
  })
})

describe('noAnswerMessage', () => {
  it('says what may have happened and how to find out', () => {
    expect(noAnswerMessage('Pode ter gravado', 'procure', null)).toBe(
      'O servidor não respondeu. Pode ter gravado: procure antes de tentar de novo.',
    )
  })

  it('warns that the list is old when it could not be reloaded either', () => {
    expect(noAnswerMessage('Pode ter gravado', 'procure', 'Network Error')).toBe(
      'O servidor não respondeu, e a lista está desatualizada. '
        + 'Pode ter gravado: recarregue a página e procure antes de tentar de novo.',
    )
  })
})
