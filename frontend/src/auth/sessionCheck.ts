/**
 * Any request can be the one that finds out the session is over: it expired, or
 * the account was deleted or changed. But a 401 can also be about something else
 * (a Helm registry refusing its login), so the request only raises the question
 * and AuthContext answers it by asking who is signed in.
 */
const EVENT = 'kubemind:check-session'

export function requestSessionCheck() {
  window.dispatchEvent(new Event(EVENT))
}

export function onSessionCheck(check: () => void): () => void {
  window.addEventListener(EVENT, check)
  return () => window.removeEventListener(EVENT, check)
}
