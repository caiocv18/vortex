import { isAxiosError } from 'axios'

/**
 * What to tell the user when a delete fails. Only a 409 carries a reason written for them (other records still use
 * this one). Any other body may hold internal detail, like the exception text a 500 returns outside production, so
 * those get the generic message.
 */
export function deleteErrorMessage(error: unknown): string {
  if (isAxiosError<{ message?: string } | undefined>(error) && error.response?.status === 409) {
    const reason = error.response.data?.message
    if (reason) return reason
  }
  return 'Não foi possível concluir a exclusão.'
}
