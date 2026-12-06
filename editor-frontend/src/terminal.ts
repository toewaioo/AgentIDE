/**
 * xterm.js terminal host (Phase 6 — wired to the real PTY).
 *
 * - @xterm/xterm 6.0.0, scoped addons (fit / serialize / search).
 * - The terminal NEVER invents output. Android pushes real PTY bytes
 *   to window.__agentIDE_terminalData(text); keystrokes go up through
 *   window.AgentIDE.postMessage as {type:'terminal.input', data}
 *   (only while this page is showing the terminal view — the same
 *   page also hosts the editor, whose bridge must never receive
 *   terminal input). Size changes go up as {type:'terminal.resize'}.
 * - Scrollback is bounded (1000 lines) to protect low-RAM devices.
 */
import { Terminal } from '@xterm/xterm'
import { FitAddon } from '@xterm/addon-fit'
import { SerializeAddon } from '@xterm/addon-serialize'
import { SearchAddon } from '@xterm/addon-search'
import '@xterm/xterm/css/xterm.css'

const container = document.getElementById('terminal')
if (!container) {
  throw new Error('Terminal container #terminal is missing.')
}

export const terminal = new Terminal({
  allowProposedApi: true,
  cursorBlink: true,
  fontFamily: "'JetBrains Mono', 'Roboto Mono', monospace",
  fontSize: 14,
  scrollback: 1000,
  theme: {
    background: '#0d1117',
    foreground: '#e6edf3',
    cursor: '#2ea97c',
  },
})

const fitAddon = new FitAddon()
const serializeAddon = new SerializeAddon()
const searchAddon = new SearchAddon()
terminal.loadAddon(fitAddon)
terminal.loadAddon(serializeAddon)
terminal.loadAddon(searchAddon)
terminal.open(container)
fitAddon.fit()

// The shell prints its own banner/prompt; this page adds nothing
// except a marker that the terminal view is live. When the PTY
// has not started yet (Android has not called __agentIDE_terminalData),
// the screen stays empty rather than showing invented output.
terminal.writeln('AgentIDE terminal — waiting for the shell…')

window.addEventListener('resize', resizeTerminal)
window.setTimeout(resizeTerminal, 300)
window.setTimeout(resizeTerminal, 1000)

// Device-test fix (2026-11-29, v0.3.4): same 0-height failure as
// the editor — the % height chain resolves to 0 in the app's
// WebView, so xterm has no surface. Size the container explicitly
// from the viewport before fitting.
function resizeTerminal(): void {
  const height = window.innerHeight
  if (height > 0) {
    container?.style.setProperty('height', `${height}px`)
  }
  fitAddon.fit()
  postToAndroid({ type: 'terminal.resize' })
}

/** True while this page is showing the terminal view (not the editor). */
function isTerminalView(): boolean {
  return document.body.getAttribute('data-view') === 'terminal'
}

function postToAndroid(message: unknown): void {
  if (!isTerminalView()) return
  const bridge = (window as unknown as { AgentIDE?: { postMessage: (json: string) => void } }).AgentIDE
  if (!bridge) return
  bridge.postMessage(JSON.stringify(message))
}

// Keystrokes (including paste) go to the PTY via Android.
terminal.onData((data: string) => {
  postToAndroid({ type: 'terminal.input', data })
})

/** Called by Android with real PTY bytes (Phase 6). */
declare global {
  interface Window {
    __agentIDE_terminalData?: (text: string) => void
    __agentIDE_terminalResize?: () => { cols: number; rows: number }
    AgentIDE?: { postMessage: (json: string) => void }
  }
}

window.__agentIDE_terminalData = (text: string): void => {
  terminal.write(text)
}

window.__agentIDE_terminalResize = () => {
  fitAddon.fit()
  return { cols: terminal.cols, rows: terminal.rows }
}

/** Serialised scrollback, used by session restore (Phase 12). */
export function serializeScrollback(): string {
  return serializeAddon.serialize()
}

export function searchTerminal(query: string): void {
  searchAddon.findNext(query)
}
