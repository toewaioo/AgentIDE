/**
 * Monaco editor host (Phase 3 — tabs, autosave, cursor restore,
 * search/replace, window hooks for the Android side).
 *
 * - Monaco 0.58.0, ESM import, bundled locally by Vite. No CDN.
 * - The editor never reads files itself: content arrives through the
 *   Android bridge (file.read) and saves go back the same way
 *   (file.write). The editor holds no filesystem access of its own.
 * - Workers are loaded from the same local asset directory
 *   (see getWorkerUrl below); no worker is fetched remotely.
 * - One model per open file, kept in `models` keyed by path, so
 *   switching tabs never loses unsaved content.
 * - Mobile caveat (documented in docs/TECHNICAL_DECISIONS.md):
 *   Monaco is not officially supported on mobile browsers/WebView.
 *   Phase 3 validates touch editing, the virtual keyboard and
 *   performance on real hardware and records the outcome; if Monaco
 *   proves unusable on phones, the fallback is a plain-text editor
 *   for small files, not a fake Monaco.
 *
 * Known limitation: no DiffEditor hook (`__agentIDE_openDiff`) —
 * a diff editor needs its own container and layout, which is not
 * straightforward in the single-#editor page; it is a Phase 10 item,
 * not faked here.
 */
import * as monaco from 'monaco-editor'
import { sendBridgeMessage } from './bridge'
import editorWorker from 'monaco-editor/editor/editor.worker.js?worker'
import jsonWorker from 'monaco-editor/language/json/json.worker.js?worker'
import cssWorker from 'monaco-editor/language/css/css.worker.js?worker'
import htmlWorker from 'monaco-editor/language/html/html.worker.js?worker'
import tsWorker from 'monaco-editor/language/typescript/ts.worker.js?worker'

// Monaco workers must resolve against the local asset base, not a CDN.
// Vite's `?worker` imports bundle each worker with a content hash and
// give back a constructor — no guessed filenames. The previous
// getWorkerUrl returned './editor.worker.js' etc., but the built
// files are hashed (`assets/json.worker-<hash>.js`), so every worker
// request 404'd and language services never started (device test,
// 2026-11-29).
self.MonacoEnvironment = {
  getWorker(_moduleId: string, label: string): Worker {
    if (label === 'json') return new jsonWorker()
    if (label === 'css' || label === 'scss' || label === 'less') return new cssWorker()
    if (label === 'html' || label === 'handlebars' || label === 'razor') return new htmlWorker()
    if (label === 'typescript' || label === 'javascript') return new tsWorker()
    return new editorWorker()
  },
}

const container = document.getElementById('editor')
if (!container) {
  throw new Error('Editor container #editor is missing.')
}

export const editor = monaco.editor.create(container, {
  automaticLayout: true,
  fontFamily: "'JetBrains Mono', 'Roboto Mono', monospace",
  fontSize: 14,
  language: 'plaintext',
  minimap: { enabled: true },
  folding: true,
  theme: 'vs-dark',
  value: '',
  wordWrap: 'off',
})

// Signal the load watchdog in index.html: the editor started.
;(window as unknown as { __agentIDE_ready?: boolean }).__agentIDE_ready = true

// Device-test fix (2026-11-29, v0.3.4): on Ko's phone the debug
// line read `editor 384x0` — the % height chain (html/body/#editor
// height: 100%) resolves to 0 in the app's WebView even though the
// viewport is tall, so Monaco has no surface and no cursor can be
// placed. Size the container explicitly from the viewport instead;
// this bypasses the broken chain regardless of its cause.
function relayout(): void {
  const height = window.innerHeight
  if (height > 0) {
    container?.style.setProperty('height', `${height}px`)
  }
  try {
    editor.layout()
  } catch {
    // Layout before first paint can throw; the delayed passes retry.
  }
}
window.addEventListener('resize', relayout)
window.setTimeout(relayout, 300)
window.setTimeout(relayout, 1000)

// NOTE (v0.3.5): the editor is now native Compose — this Monaco
// module only still runs because the terminal screen loads the same
// page. The debug line was removed with the native editor (it would
// otherwise print on the terminal screen too).

/** One Monaco model per open file, keyed by workspace-relative path. */
const models = new Map<string, monaco.editor.ITextModel>()

let currentPath: string | null = null
let saveTimer: number | undefined
let autoSaveDelay = 1000
let autoSaveEnabled = true

/**
 * Opens a file through the Android bridge and shows it in Monaco.
 * Reuses the existing model for the path (preserving unsaved edits);
 * otherwise reads the file and creates a model for it. When
 * `line`/`column` are given, the cursor is restored after the model
 * is attached.
 */
export async function openFile(path: string, line?: number, column?: number): Promise<void> {
  const existing = models.get(path)
  if (existing) {
    currentPath = path
    editor.setModel(existing)
    relayout()
  } else {
    const payload = await sendBridgeMessage('file.read', { path })
    const content = typeof payload.content === 'string' ? payload.content : ''
    const language = typeof payload.language === 'string' ? payload.language : 'plaintext'
    currentPath = path
    const model = monaco.editor.createModel(content, language, monaco.Uri.file(path))
    models.set(path, model)
    editor.setModel(model)
    relayout()
  }
  if (typeof line === 'number' && line >= 1) {
    setCursor(line, typeof column === 'number' ? column : 1)
  }
}

/** Saves the current model back through the bridge. */
export async function saveFile(): Promise<void> {
  if (currentPath === null) return
  const content = editor.getValue()
  await sendBridgeMessage('file.write', { path: currentPath, content })
}

/** Disposes the model for `path`; switches to another open model, if any. */
export function closeFile(path: string): void {
  const model = models.get(path)
  if (!model) return
  models.delete(path)
  model.dispose()
  if (currentPath === path) {
    const next = models.entries().next()
    if (next.done) {
      currentPath = null
      editor.setModel(null)
    } else {
      currentPath = next.value[0]
      editor.setModel(next.value[1])
    }
    relayout()
  }
}

/** Moves the cursor, clamped to the current model. No-op without a model. */
export function setCursor(line: number, column: number): void {
  const model = editor.getModel()
  if (model === null) return
  const lineNumber = Math.min(Math.max(1, line), model.getLineCount())
  const maxColumn = model.getLineMaxColumn(lineNumber)
  editor.setPosition({ lineNumber, column: Math.min(Math.max(1, column), maxColumn) })
}

// Content changes: tell Android the tab is dirty, then debounce autosave.
editor.onDidChangeModelContent(() => {
  if (currentPath === null) return
  const path = currentPath
  void sendBridgeMessage('content.changed', { path }).catch(() => undefined)
  if (!autoSaveEnabled) return
  window.clearTimeout(saveTimer)
  saveTimer = window.setTimeout(() => {
    void saveFile().catch((err: unknown) => {
      // Autosave failure is surfaced by the editor UI in Phase 3;
      // it is never hidden and never retried silently in a loop.
      console.error('Autosave failed:', err)
    })
  }, autoSaveDelay)
})

// Notify Android of cursor moves so the Kotlin side can restore them.
editor.onDidChangeCursorPosition((e) => {
  if (currentPath === null) return
  void sendBridgeMessage('cursor.changed', {
    path: currentPath,
    line: e.position.lineNumber,
    column: e.position.column,
  }).catch(() => undefined)
})

// -- Window hooks called by Kotlin via evaluateJavascript -------------

window.__agentIDE_openFile = (path: string, line?: number, column?: number): Promise<void> =>
  openFile(path, line, column)

window.__agentIDE_saveFile = (): Promise<void> => saveFile()

window.__agentIDE_closeFile = (path: string): void => closeFile(path)

window.__agentIDE_setCursor = (line: number, column: number): void => setCursor(line, column)

window.__agentIDE_setFontSize = (size: number): void => {
  editor.updateOptions({ fontSize: size })
}

window.__agentIDE_setAutoSaveDelay = (ms: number): void => {
  autoSaveDelay = ms
}

window.__agentIDE_setAutoSaveEnabled = (enabled: boolean): void => {
  autoSaveEnabled = enabled
}

window.__agentIDE_setTheme = (dark: boolean): void => {
  monaco.editor.setTheme(dark ? 'vs-dark' : 'vs')
}

window.__agentIDE_find = (): void => {
  void editor.getAction('actions.find')?.run()
}

window.__agentIDE_replace = (): void => {
  void editor.getAction('editor.action.startFindReplaceAction')?.run()
}
