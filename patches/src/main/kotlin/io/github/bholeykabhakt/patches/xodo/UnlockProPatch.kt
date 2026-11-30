package io.github.bholeykabhakt.patches.xodo

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_XODO
import io.github.bholeykabhakt.patches.utils.logMatch
import io.github.bholeykabhakt.patches.utils.returnEarly

/** Reports a Google Play Pro purchase, which every Pro check derives from, and a subscribed status. */
@Suppress("unused")
val unlockProPatch = patch(
    name = "Unlock Pro",
) {
    compatibleWith(COMPATIBILITY_XODO)

    dependsOn(disableTamperCheckPatch)

    execute {
        val setter = GooglePlayProSetterFingerprint.logMatch
        val getter = setter.instructionMatches[2].getInstruction<ReferenceInstruction>().reference as MethodReference
        if (getter.definingClass != setter.classDef.type || getter.returnType != "Z" || getter.parameterTypes.isNotEmpty()) {
            throw PatchException("Unexpected Google Play Pro getter: $getter")
        }
        setter.classDef.methods.single { it.name == getter.name && it.returnType == "Z" && it.parameterTypes.isEmpty() }
            .returnEarly(true)

        val status = SubscriptionStatusFingerprint.logMatch.method
        status.addInstructions(0, "sget-object p1, ${status.returnType}->SUBSCRIBED:${status.returnType}\nreturn-object p1")
    }
}
