package io.github.bholeykabhakt.patches.simurelay

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_SIMURELAY
import io.github.bholeykabhakt.patches.utils.logMatch
import io.github.bholeykabhakt.patches.utils.requireFreeRegisters
import io.github.bholeykabhakt.patches.utils.requireMethod

/** Play purchase JSON (smali-escaped) of the full-version product. */
private const val FAKE_PURCHASE = "{\\\"orderId\\\":\\\"GPA.0000-0000-0000-00000\\\"," +
    "\\\"packageName\\\":\\\"com.mordiastudio.simurelayfree\\\",\\\"productId\\\":\\\"premium_id\\\"," +
    "\\\"purchaseTime\\\":1700000000000,\\\"purchaseState\\\":0,\\\"purchaseToken\\\":\\\"morphe\\\"," +
    "\\\"quantity\\\":1,\\\"acknowledged\\\":true}"

/**
 * The Dart side rebuilds ownership from Play on every start, so the full-version purchase is added to every
 * list Play returns: prepended to `fromPurchasesList(List<Purchase>)`'s input, `Purchase` being the type its
 * loop casts to.
 */
@Suppress("unused")
val unlockAllFeaturesPatch = patch(
    name = "Unlock All Features",
) {
    compatibleWith(COMPATIBILITY_SIMURELAY)

    execute {
        val translator = PurchasesTranslatorFingerprint.logMatch.method
        val purchase = translator.implementation!!.instructions.firstNotNullOfOrNull {
            if (it.opcode != Opcode.CHECK_CAST) null else ((it as ReferenceInstruction).reference as TypeReference).type
        } ?: throw PatchException("No Purchase type in ${translator.definingClass}->${translator.name}")
        requireMethod(purchase, "<init>", listOf("Ljava/lang/String;", "Ljava/lang/String;"), "V", isStatic = false)
        translator.requireFreeRegisters(4)
        translator.addInstructions(
            0,
            """
                move-object/from16 v3, p0
                new-instance v0, Ljava/util/ArrayList;
                invoke-direct {v0}, Ljava/util/ArrayList;-><init>()V
                if-eqz v3, :fake
                invoke-virtual {v0, v3}, Ljava/util/ArrayList;->addAll(Ljava/util/Collection;)Z
                :fake
                new-instance v1, $purchase
                const-string v2, "$FAKE_PURCHASE"
                const-string v3, ""
                invoke-direct {v1, v2, v3}, $purchase-><init>(Ljava/lang/String;Ljava/lang/String;)V
                invoke-virtual {v0, v1}, Ljava/util/ArrayList;->add(Ljava/lang/Object;)Z
                move-object/from16 p0, v0
            """,
        )
    }
}
