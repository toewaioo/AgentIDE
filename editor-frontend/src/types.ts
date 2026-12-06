/**
 * Shared bridge types for the AgentIDE editor frontend.
 *
 * The wire format mirrors :editor:bridge EditorBridgeProtocol exactly:
 * every message is { id, type, payload }. The Android side is the
 * authority — it validates ids, types and payloads, and every path
 * is checked against the workspace root before any filesystem access.
 */

export type BridgeMessageType =
  | 'file.read'
  | 'file.write'
  | 'file.list'
  | 'diagnostics.request'
  | 'cursor.changed'
  | 'content.changed'
  | 'cancel'

export interface BridgeMessage {
  id: string
  type: BridgeMessageType
  payload: Record<string, unknown>
}

export interface AndroidBridge {
  /** Injected by Android via addJavascriptInterface as `window.AgentIDE`. */
  postMessage(json: string): void
}

declare global {
  interface Window {
    AgentIDE?: AndroidBridge
    /** Called by Android to deliver a response message (JSON string). */
    __agentIDE_onMessage?: (json: string) => void
    /** Window hooks called by Kotlin (see editor-frontend/src/editor.ts). */
    __agentIDE_openFile?: (path: string, line?: number, column?: number) => Promise<void>
    __agentIDE_saveFile?: () => Promise<void>
    __agentIDE_closeFile?: (path: string) => void
    __agentIDE_setCursor?: (line: number, column: number) => void
    __agentIDE_setFontSize?: (size: number) => void
    __agentIDE_setAutoSaveDelay?: (ms: number) => void
    __agentIDE_setAutoSaveEnabled?: (enabled: boolean) => void
    __agentIDE_setTheme?: (dark: boolean) => void
    __agentIDE_find?: () => void
    __agentIDE_replace?: () => void
  }
}

let counter = 0
export function nextId(): string {
  counter += 1
  return `req-${Date.now().toString(36)}-${counter}`
}
