package io.github.bholeykabhakt.patches.stellarium

import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_STELLARIUM

/** Adds a dialog to download, import or remove the extended deep catalog. */

private const val MAIN_ACTIVITY = "Lcom/stellariumlabs/stellarium/mobile/StellariumFree;"
private const val QT_ACTIVITY_BASE = "Lorg/qtproject/qt/android/QtActivityBase;"
private const val DOWNLOADER =
    "Lio/github/bholeykabhakt/extension/stellariumassetpack/CatalogDownloader;"
private const val FETCH_LIB = "libQt6Sensors_arm64-v8a.so"

private object Bundled

@Suppress("unused")
val installExtendedCatalogPatch = patch(
    name = "Install Extended (Deep Sky) Catalog",
    description = "Download or import the deep sky catalog. Long-press the app icon to open it again.",
) {
    compatibleWith(COMPATIBILITY_STELLARIUM)
    dependsOn(loadExtendedCatalogShimPatch)

    execute {
        val lib = Bundled::class.java.getResourceAsStream("/stellarium/$FETCH_LIB")?.use { it.readBytes() }
            ?: throw PatchException("$FETCH_LIB is missing from the patches file")
        val target = resourceFile("lib/arm64-v8a/$FETCH_LIB", true)
        if (target.exists()) throw PatchException("the app already has a lib/arm64-v8a/$FETCH_LIB")
        target.apply { parentFile?.mkdirs() }.writeBytes(lib)

        val activity = mutableClassDefBy(MAIN_ACTIVITY)
        val onResume = activity.methods.firstOrNull {
            it.name == "onResume" && it.parameterTypes.isEmpty() && it.returnType == "V"
        } ?: throw PatchException("$MAIN_ACTIVITY.onResume() not found")

        onResume.addInstructions(
            0,
            "invoke-static { p0 }, $DOWNLOADER->maybePrompt(Landroid/app/Activity;)V",
        )

        val onNewIntent = mutableClassDefBy(QT_ACTIVITY_BASE).methods.firstOrNull {
            it.name == "onNewIntent" && it.parameterTypes.singleOrNull()?.toString() == "Landroid/content/Intent;"
        } ?: throw PatchException("$QT_ACTIVITY_BASE.onNewIntent(Intent) not found")
        onNewIntent.addInstructions(
            0,
            "invoke-static { p0, p1 }, $DOWNLOADER->onNewIntent(Landroid/app/Activity;Landroid/content/Intent;)V",
        )
    }
}
