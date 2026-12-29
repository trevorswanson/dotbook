/** Whose journal a device has. The username is empty until the first account has been set up. */
export interface Account {
  id: string
  username: string
  admin: boolean
  email?: string
  /** False for an account that was made at the sign-in provider and never got a password. */
  password?: boolean
  /** Whether it can sign in at the provider. */
  linked?: boolean
  /** Whether the journal is encrypted. */
  sealed?: boolean
  /** When the encrypted journal that nobody could open is deleted. */
  shelved?: number
}

/** The account was deleted, and is erased for good at `until`. The ticket takes that back, or erases it at once. */
export class Leaving extends Error {
  constructor(
    public account: string,
    public ticket: string,
    public until: number,
  ) {
    super('leaving')
  }
}

/** Whether a device that has the journal of `had` may sign in to `to`. If not, that journal would be sent there. */
export function mayTakeOver(had: Account | null, to: Account) {
  if (had?.id === to.id) return true
  // From before accounts, or before it had a name. That journal belongs to the first account, which is the admin's.
  if (!had?.username) return to.admin
  // The server was set up from nothing again, and gets the journal back from this device.
  return had.username === to.username
}
