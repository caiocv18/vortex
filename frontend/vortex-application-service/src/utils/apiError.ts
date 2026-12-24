import { isAxiosError } from 'axios'

/**
 * What to tell the user when a write fails. Only a 409 carries a reason written for them (the record is in use, or its
 * name is taken). Any other body may hold internal detail, like the exception text a 500 returns outside production,
 * so those get the generic message of the screen.
 */
export function refusalMessage(error: unknown, generic: string): string {
  if (isAxiosError<{ message?: string } | undefined>(error) && error.response?.status === 409) {
    const reason = error.response.data?.message
    if (reason) return reason
  }
  return generic
}
