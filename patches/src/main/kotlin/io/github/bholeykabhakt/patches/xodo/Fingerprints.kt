package io.github.bholeykabhakt.patches.xodo

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.OpcodesFilter
import app.morphe.patcher.fieldAccess
import app.morphe.patcher.methodCall
import com.android.tools.smali.dexlib2.Opcode

/** The Pro holder's Google Play setter; its first call is the "Pro through Google Play" getter. */
internal object GooglePlayProSetterFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("I", "Ljava/lang/String;"),
    strings = listOf("Monthly", "Yearly"),
    filters = OpcodesFilter.opcodesToFilters(
        Opcode.IPUT,
        Opcode.IPUT_OBJECT,
        Opcode.INVOKE_VIRTUAL,
        Opcode.MOVE_RESULT,
    ),
)

internal object TamperCheckFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("Lviewer/CompleteReaderMainActivity;"),
    filters = listOf(methodCall(definingClass = "Ljava/util/zip/Inflater;", name = "setInput")),
)

/** Read by onboarding instead of the Pro check. */
internal object SubscriptionStatusFingerprint : Fingerprint(
    parameters = listOf("Ljava/lang/Boolean;", "L"),
    filters = listOf(
        fieldAccess(opcode = Opcode.SGET_OBJECT, name = "SUBSCRIBED"),
        fieldAccess(opcode = Opcode.SGET_OBJECT, name = "FREE"),
        fieldAccess(opcode = Opcode.SGET_OBJECT, name = "UNKNOWN"),
    ),
)

private const val CONSENT_MANAGER = "Lcom/osano/mobile_sdk/ConsentManager;"
private const val CONSENT_CATEGORY = "Lcom/osano/mobile_sdk/data/model/Category;"

internal object ApplyConsentFingerprint : Fingerprint(
    returnType = "V",
    parameters = listOf("Landroid/content/Context;", "Ljava/util/Collection;"),
    filters = listOf(
        fieldAccess(opcode = Opcode.SGET_OBJECT, definingClass = CONSENT_CATEGORY, name = "Analytics"),
        fieldAccess(opcode = Opcode.SGET_OBJECT, definingClass = CONSENT_CATEGORY, name = "Marketing"),
        fieldAccess(opcode = Opcode.SGET_OBJECT, definingClass = CONSENT_CATEGORY, name = "Personalization"),
    ),
)

/** Re-checked by the SDKs at start-up. */
internal class ConsentedToFingerprint(category: String) : Fingerprint(
    returnType = "Z",
    parameters = emptyList(),
    filters = listOf(
        methodCall(definingClass = CONSENT_MANAGER, name = "getConsentedCategories"),
        fieldAccess(opcode = Opcode.SGET_OBJECT, definingClass = CONSENT_CATEGORY, name = category),
    ),
)

internal val AnalyticsConsentFingerprint = ConsentedToFingerprint("Analytics")
internal val MarketingConsentFingerprint = ConsentedToFingerprint("Marketing")

internal object BillingLoggerFingerprint : Fingerprint(
    returnType = "V",
    strings = listOf("BillingLogger", "Skipping logging since initialization failed."),
)
