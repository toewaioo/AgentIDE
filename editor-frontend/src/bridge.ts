/**
 * Bridge client: the frontend half of the EditorBridge protocol.
 *
 * - Sends typed JSON messages to Android through window.AgentIDE.postMessage.
 * - Receives responses through window.__agentIDE_onMessage (set here,
 *   called by Kotlin via evaluateJavascript).
 * - Every request returns a Promise that resolves with the response
 *   payload or rejects with the error payload. No request is ever
 *   answered with invented data.
 * - If the Android bridge is absent (e.g. the page was opened outside
 *   the app), every call rejects immediately instead of failing silently.
 */
import type { BridgeMessage, BridgeMessageType } from './types'
import { nextId } from './types'

type Pending = {
  resolve: (payload: Record<string, unknown>) => void
  reject: (error: Error) => void
}

const pending = new Map<string, Pending>()

function postToAndroid(message: BridgeMessage): void {
  if (!window.AgentIDE) {
    throw new Error('Android bridge is not available (window.AgentIDE is missing).')
  }
  window.AgentIDE.postMessage(JSON.stringify(message))
}

export function sendBridgeMessage(
  type: BridgeMessageType,
  payload: Record<string, unknown>,
): Promise<Record<string, unknown>> {
  const id = nextId()
  return new Promise((resolve, reject) => {
    pending.set(id, { resolve, reject })
    try {
      postToAndroid({ id, type, payload })
    } catch (err) {
      pending.delete(id)
      reject(err instanceof Error ? err : new Error(String(err)))
    }
  })
}

/** Called by Android with one response JSON string per message. */
window.__agentIDE_onMessage = (rawJson: string): void => {
  // Responses carry response types (file.content, file.saved, error, ...)
  // which are NOT in BridgeMessageType (request types), so the parsed
  // message is typed loosely here and matched on its `type` string.
  let message: { id: string; type: string; payload: Record<string, unknown> }
  try {
    message = JSON.parse(rawJson) as { id: string; type: string; payload: Record<string, unknown> }
  } catch {
    return // Malformed response: nothing pending can be matched; drop it.
  }
  const entry = pending.get(message.id)
  if (!entry) return
  pending.delete(message.id)
  if (message.type === 'error') {
    const code = typeof message.payload.code === 'string' ? message.payload.code : 'error'
    const detail = typeof message.payload.message === 'string' ? message.payload.message : 'Unknown error'
    entry.reject(new Error(`${code}: ${detail}`))
  } else {
    entry.resolve(message.payload)
  }
}

export function cancelRequest(id: string): void {
  try {
    postToAndroid({ id, type: 'cancel', payload: {} })
  } catch {
    // Cancellation is best-effort; the pending promise stays until answered.
  }
  pending.delete(id)
}
