package com.agentide.feature.editor

import android.content.Context
import com.agentide.feature.editor.sora.SoraLanguage

/**
 * First-use warm-up (v0.9.0, Sora in v0.23.0).
 *
 * Ko reported the FIRST Workspace → Editor switch is very slow
 * while later switches are fine: the first switch pays every
 * one-time cost at once — the editor's classes load and the JIT
 * compiles them, all on the UI thread mid-navigation. Later
 * switches are warm, so they feel fine.
 *
 * This runs once at app start, on a background thread, so the
 * first switch is already warm: it loads the Sora grammar
 * registry (`textmate/languages.json` + the asset file provider)
 * now, so the first editor open does not pay that parse on the
 * UI thread. The composables themselves cannot be warmed without
 * rendering them, and the first text layout is unavoidable.
 *
 * Best-effort: the caller wraps it in runCatching; a warm-up
 * failure must never affect startup. A null context (unit
 * tests) is a no-op.
 */
object StartupWarmUp {

    fun warmUp(context: Context? = null) {
        context?.let { SoraLanguage.ensureInitialized(it.assets) }
    }
}
