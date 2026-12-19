package io.github.bholeykabhakt.patches.stellarium

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.Method
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_STELLARIUM

/** Nameless dependency of [installExtendedCatalogPatch]: loads the extended catalog from the app's files dir. */

private const val ASSET_PACK_LOCATION =
    "Lcom/google/android/play/core/assetpacks/AssetPackLocation;"
private const val ASSET_SHIM = "Lio/github/bholeykabhakt/extension/stellariumassetpack/AssetShim;"

/** Concrete `getPackLocation(String)` returning an `AssetPackLocation` (skips the abstract interface decl). */
private fun Method.isPackLocationGetter() = name == "getPackLocation" && returnType == ASSET_PACK_LOCATION &&
    parameterTypes.singleOrNull()?.toString() == "Ljava/lang/String;" && implementation != null

@Suppress("unused")
val loadExtendedCatalogShimPatch = patch {
    compatibleWith(COMPATIBILITY_STELLARIUM)
    extendWith("extensions/stellariumassetpack.mpe")

    execute {
        var patched = 0
        classDefForEach { classDef ->
            // Don't rewrite the shim/extension itself.
            if (classDef.type.startsWith("Lio/github/bholeykabhakt/extension/")) return@classDefForEach
            if (classDef.type == ASSET_PACK_LOCATION) return@classDefForEach
            if (classDef.methods.none { it.isPackLocationGetter() }) return@classDefForEach

            mutableClassDefBy(classDef.type).methods.filter { it.isPackLocationGetter() }.forEach { method ->

                // Return the shim's location (or null) before Play Core's own logic.
                method.addInstructions(
                    0,
                    """
                        invoke-static { p1 }, $ASSET_SHIM->getPackLocation(Ljava/lang/String;)$ASSET_PACK_LOCATION
                        move-result-object v0
                        return-object v0
                    """,
                )
                patched++
            }
        }
        if (patched == 0) {
            throw PatchException(
                "No concrete AssetPackManager.getPackLocation(String) found — " +
                        "Play Core layout changed; re-check the shim hook.",
            )
        }
    }
}
