package io.github.bholeykabhakt.patches.speedtest.cards

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.methodCall

private const val MAINVIEW = "Lcom/ookla/commoncardsframework/mainview/"

/** Card-order manager constructor: seeds the card-list StateFlow with the default order. */
internal object CardOrderManagerInitFingerprint : Fingerprint(
    definingClass = MAINVIEW,
    name = "<init>",
    strings = listOf("CardOrderConfigManagerImpl"),
)

/** Applies the remote card order: `listOf(speedtest card) + decoded list` into the StateFlow. */
internal object CardOrderConfigCollectorFingerprint : Fingerprint(
    definingClass = MAINVIEW,
    strings = listOf("Failed to parse card order config, using default config. Error: "),
    filters = listOf(
        methodCall(
            definingClass = "Lkotlin/collections/CollectionsKt;",
            name = "plus",
            parameters = listOf("Ljava/util/Collection;", "Ljava/lang/Iterable;"),
            returnType = "Ljava/util/List;",
        ),
    ),
)

/** Analytics code per card type: `instance-of <card class>`, then "sur" / "art" / "cys" / "dto". */
internal object CardAnalyticsCodeFingerprint : Fingerprint(
    definingClass = MAINVIEW,
    returnType = "Ljava/lang/String;",
    strings = listOf("sur", "art", "cys", "dto"),
)
