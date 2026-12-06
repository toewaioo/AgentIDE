/**
 * LSP diagnostics rendering for the Monaco editor (Phase 11).
 *
 * The Kotlin side answers a `diagnostics.request` with a `diagnostics`
 * response; the :feature:editor UI (another agent's wiring) then calls
 * `window.__agentIDE_showDiagnostics(path, diagnosticsJson)` — this
 * file only provides that function. It takes the diagnostics payload
 * (0-based line/column, severity "error" | "warning" | "info" |
 * "hint") and paints them as Monaco model markers. It never invents
 * diagnostics: an empty array clears the markers.
 *
 * Loaded after editor.ts so the exported `editor` instance exists.
 * No dependency beyond monaco + the editor instance.
 */
import * as monaco from 'monaco-editor'
import { editor } from './editor'

/** One diagnostic, exactly as the bridge DiagnosticsPayload sends it. */
export interface LspDiagnosticJson {
  path: string
  line: number
  column: number
  endLine: number
  endColumn: number
  severity: string
  message: string
  source?: string | null
}

/** LSP string severity -> Monaco MarkerSeverity (monaco 0.58 values). */
function severityToMonaco(severity: string): monaco.MarkerSeverity {
  switch (severity) {
    case 'error':
      return monaco.MarkerSeverity.Error // 8
    case 'warning':
      return monaco.MarkerSeverity.Warning // 4
    case 'hint':
      return monaco.MarkerSeverity.Hint // 1
    case 'info':
    default:
      return monaco.MarkerSeverity.Info // 2
  }
}

declare global {
  interface Window {
    /**
     * Called by the Android side with the diagnostics for one file.
     * `diagnosticsJson` is a JSON string of LspDiagnosticJson[].
     * Markers are applied only when the open model is that file;
     * otherwise the call is ignored (never painted on the wrong file).
     */
    __agentIDE_showDiagnostics?: (path: string, diagnosticsJson: string) => void
  }
}

window.__agentIDE_showDiagnostics = (path: string, diagnosticsJson: string): void => {
  let parsed: unknown
  try {
    parsed = JSON.parse(diagnosticsJson) as unknown
  } catch {
    return // Malformed payload: leave existing markers untouched.
  }
  if (!Array.isArray(parsed)) return
  const model = editor.getModel()
  if (model === null) return
  // Only paint markers on the model for this file.
  const modelPath = model.uri.path
  if (modelPath !== path && !modelPath.endsWith(`/${path}`) && !modelPath.endsWith(path)) {
    return
  }
  const markers: monaco.editor.IMarkerData[] = (parsed as LspDiagnosticJson[]).map((d) => ({
    severity: severityToMonaco(d.severity),
    message: d.message,
    source: d.source ?? undefined,
    // LSP is 0-based; Monaco markers are 1-based.
    startLineNumber: d.line + 1,
    startColumn: d.column + 1,
    endLineNumber: d.endLine + 1,
    endColumn: d.endColumn + 1,
  }))
  monaco.editor.setModelMarkers(model, 'lsp', markers)
}
