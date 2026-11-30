package io.github.bholeykabhakt.patches.xodo

import app.morphe.patcher.patch.patch
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_XODO
import io.github.bholeykabhakt.patches.utils.logMatch
import io.github.bholeykabhakt.patches.utils.returnEarly

/** Skips the start-up tamper check, which crashes re-signed builds. */
val disableTamperCheckPatch = patch {
    compatibleWith(COMPATIBILITY_XODO)

    execute {
        TamperCheckFingerprint.logMatch.method.returnEarly()
    }
}
