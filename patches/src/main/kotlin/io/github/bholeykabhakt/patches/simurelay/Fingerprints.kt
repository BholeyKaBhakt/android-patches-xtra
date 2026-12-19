package io.github.bholeykabhakt.patches.simurelay

import app.morphe.patcher.Fingerprint

/** in_app_purchase_android's `fromPurchasesList`: Play `Purchase`s to the Dart-side records. */
internal object PurchasesTranslatorFingerprint : Fingerprint(
    returnType = "Ljava/util/List;",
    parameters = listOf("Ljava/util/List;"),
    strings = listOf("obfuscatedAccountId", "pendingPurchaseUpdate", "purchaseState"),
)
