import { isAxiosError } from 'axios'

// Refusals about the balance: it does not cover an exit or the undoing of an entry already used, or it would pass the
// largest number the column holds. They are a 400, so only the code tells them from a malformed request
const BALANCE_REFUSALS = new Set(['ESTOQUE_INSUFICIENTE', 'SALDO_ACIMA_DO_MAXIMO'])

/**
 * What to tell the user when a write fails. Only two kinds of refusal carry a reason written for them: a 409 (the record
 * is in use, or its name is taken) and the ones about the balance. Any other body may hold internal detail, like the
 * exception text a 500 returns outside production, so those get the generic message of the screen.
 */
export function refusalMessage(error: unknown, generic: string): string {
  if (isAxiosError<{ message?: string; errorCode?: string } | undefined>(error) && error.response) {
    const { status, data } = error.response
    if (data?.message && (status === 409 || BALANCE_REFUSALS.has(data.errorCode ?? ''))) return data.message
  }
  return generic
}

/** The request left and no answer came (timeout, connection lost): nobody knows if the change was saved. */
export function gotNoAnswer(error: unknown): boolean {
  return isAxiosError(error) && !error.response
}
