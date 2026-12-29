import { isAxiosError } from 'axios'

// Refusals about the balance: it does not cover an exit or the undoing of an entry already used, or it would pass the
// largest number the column holds. They are a 400, so only the code tells them from a malformed request
const BALANCE_REFUSALS = new Set(['ESTOQUE_INSUFICIENTE', 'SALDO_ACIMA_DO_MAXIMO'])

/**
 * What to tell the user when a write fails. Only two kinds of refusal carry a reason written for them: a 409 (the record
 * is in use, its name is taken, or the same request already went with other data) and the ones about the balance. Any
 * other body may hold internal detail, like the exception text a 500 returns outside production, so those get the
 * generic message of the screen.
 */
export function refusalMessage(error: unknown, generic: string): string {
  if (isAxiosError<{ message?: string; errorCode?: string } | undefined>(error) && error.response) {
    const { status, data } = error.response
    if (data?.message && (status === 409 || BALANCE_REFUSALS.has(data.errorCode ?? ''))) return data.message
  }
  return generic
}

/** Deleting what is already gone is not a failure: an earlier answer got lost, or someone else deleted it first. */
export function ignoreAlreadyGone(error: unknown): void {
  const alreadyGone =
    isAxiosError<{ errorCode?: string } | undefined>(error) && error.response?.data?.errorCode === 'RESOURCE_NOT_FOUND'
  if (!alreadyGone) throw error
}

/**
 * The request left and nobody knows if the server carried it out: no answer came (timeout, connection lost), or a proxy
 * answered in its place after losing the server halfway (502, 504).
 */
export function gotNoAnswer(error: unknown): boolean {
  return isAxiosError(error) && (!error.response || [502, 504].includes(error.response.status))
}

/**
 * What to say when a write got no answer. Only the list knows what happened, so the screen reloads it first and passes
 * its error here: an old list would send the user to the wrong conclusion.
 */
export function noAnswerMessage(outcome: string, check: string, listError: string | null): string {
  return listError
    ? `O servidor não respondeu, e a lista está desatualizada. ${outcome}: recarregue a lista e ${check} antes de tentar de novo.`
    : `O servidor não respondeu. ${outcome}: ${check} antes de tentar de novo.`
}
