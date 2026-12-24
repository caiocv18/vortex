import { isAxiosError } from 'axios'

// The stock does not cover it: an exit larger than the balance, or undoing an entry already used. It is a 400, so only
// its code tells it from a malformed request
const NOT_ENOUGH_STOCK = 'ESTOQUE_INSUFICIENTE'

/**
 * What to tell the user when a write fails. Only two refusals carry a reason written for them: a 409 (the record is in
 * use, or its name is taken) and the lack of stock. Any other body may hold internal detail, like the exception text a
 * 500 returns outside production, so those get the generic message of the screen.
 */
export function refusalMessage(error: unknown, generic: string): string {
  if (isAxiosError<{ message?: string; errorCode?: string } | undefined>(error) && error.response) {
    const { status, data } = error.response
    if (data?.message && (status === 409 || data.errorCode === NOT_ENOUGH_STOCK)) return data.message
  }
  return generic
}

/** The request left and no answer came (timeout, connection lost): nobody knows if the change was saved. */
export function gotNoAnswer(error: unknown): boolean {
  return isAxiosError(error) && !error.response
}
