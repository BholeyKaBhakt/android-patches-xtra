package io.github.bholeykabhakt.patches.autosync

import app.morphe.patcher.patch.patch
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_AUTOSYNC
import io.github.bholeykabhakt.patches.utils.replaceNativeLibraryFromDelta

// libmega.so (the MEGA SDK) is PairIP-wrapped: its DT_INIT stub runs a libpairipcore program that decrypts it
// and resolves imports it hid. With the VM gutted MEGA crashes on load, so the delta swaps in the library as
// that program leaves it, as a plain ELF. arm64-v8a only; other ABIs keep the wrapped library.
val dePairIpNativePatch = patch {
    compatibleWith(COMPATIBILITY_AUTOSYNC)

    execute {
        replaceNativeLibraryFromDelta("lib/arm64-v8a/libmega.so", "Autosync", "/autosync/libmega-arm64.mpdelta")
    }
}
