package io.github.bholeykabhakt.patches.xodo

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import io.github.bholeykabhakt.patches.all.disableanalytics.disableAnalyticsPatch
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_XODO
import io.github.bholeykabhakt.patches.utils.logMatch
import io.github.bholeykabhakt.patches.utils.returnEarly

/**
 * Forces the app's own "deny all" consent path, which switches off Firebase, Heap, Sprig, App Center
 * and Iterable, and skips Play Billing's diagnostics logger.
 */
@Suppress("unused")
val disableTelemetryPatch = patch(
    name = "Disable Telemetry",
) {
    compatibleWith(COMPATIBILITY_XODO)

    dependsOn(disableAnalyticsPatch)

    execute {
        ApplyConsentFingerprint.logMatch.method.addInstructions(
            0,
            """
                invoke-static {}, Ljava/util/Collections;->emptyList()Ljava/util/List;
                move-result-object p2
            """,
        )
        AnalyticsConsentFingerprint.logMatch.method.returnEarly(false)
        MarketingConsentFingerprint.logMatch.method.returnEarly(false)
        BillingLoggerFingerprint.logMatch.method.returnEarly()
    }
}
