package io.github.bholeykabhakt.patches.speedtest.cards

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.extensions.InstructionExtensions.instructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.booleanOption
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference
import com.android.tools.smali.dexlib2.iface.reference.TypeReference
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodParameter
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_SPEEDTEST
import io.github.bholeykabhakt.patches.utils.logMatch

private const val FILTER = "hiddenCardsFilter"

/**
 * Drops the chosen card types from the main view's card list, both the built-in order and the remote
 * one. Card classes are R8-renamed: they're read from the app's own analytics-code mapping.
 */
@Suppress("unused")
val hideMainViewCardsPatch = patch(
    name = "Hide Main View Cards",
    description = "Hide the cards under the speedtest results.",
) {
    compatibleWith(COMPATIBILITY_SPEEDTEST)

    val hideFeedback by booleanOption(
        key = "hideFeedback",
        default = true,
        title = "Hide Feedback",
        description = "The \"would you recommend\" survey.",
    )
    val hideArticles by booleanOption(
        key = "hideArticles",
        default = true,
        title = "Hide Speedtest Articles",
        description = "Ookla's article feed.",
    )
    val hideCompare by booleanOption(
        key = "hideCompareYourSpeed",
        default = true,
        title = "Hide Compare Your Speed",
        description = "Median speeds of the providers near you.",
    )
    val hideOutages by booleanOption(
        key = "hideTopOutages",
        default = true,
        title = "Hide Top Outages",
        description = "Downdetector's top outages. The Downdetector tab stays.",
    )

    execute {
        val hidden = buildList {
            if (hideFeedback == true) add("sur")
            if (hideArticles == true) add("art")
            if (hideCompare == true) add("cys")
            if (hideOutages == true) add("dto")
        }
        if (hidden.isEmpty()) return@execute

        val typeByCode = mutableMapOf<String, String>()
        var lastType: String? = null
        CardAnalyticsCodeFingerprint.logMatch.method.instructions.forEach { insn ->
            when (val ref = (insn as? ReferenceInstruction)?.reference) {
                is TypeReference -> if (insn.opcode == Opcode.INSTANCE_OF) lastType = ref.type
                is StringReference -> lastType?.let { typeByCode.putIfAbsent(ref.string, it) }
            }
        }
        val hiddenTypes = hidden.map { typeByCode[it] ?: throw PatchException("Speedtest: no card type for \"$it\"") }

        val init = CardOrderManagerInitFingerprint.logMatch
        val manager = init.classDef
        val filter = "${manager.type}->$FILTER(Ljava/util/List;)Ljava/util/List;"
        ImmutableMethod(
            manager.type, FILTER, listOf(ImmutableMethodParameter("Ljava/util/List;", null, null)), "Ljava/util/List;",
            AccessFlags.PUBLIC.value or AccessFlags.STATIC.value, null, null,
            ImmutableMethodImplementation(5, emptyList(), null, null),
        ).toMutable().also { manager.methods.add(it) }.addInstructions(
            0,
            """
                new-instance v0, Ljava/util/ArrayList;
                invoke-direct { v0 }, Ljava/util/ArrayList;-><init>()V
                invoke-interface { p0 }, Ljava/util/List;->iterator()Ljava/util/Iterator;
                move-result-object v1
                :next
                invoke-interface { v1 }, Ljava/util/Iterator;->hasNext()Z
                move-result v2
                if-eqz v2, :done
                invoke-interface { v1 }, Ljava/util/Iterator;->next()Ljava/lang/Object;
                move-result-object v2
                ${hiddenTypes.joinToString("\n") { "instance-of v3, v2, $it\nif-nez v3, :next" }}
                invoke-interface { v0, v2 }, Ljava/util/List;->add(Ljava/lang/Object;)Z
                goto :next
                :done
                return-object v0
            """,
        )

        // Filter the List a call returns, in place, before it reaches the StateFlow.
        fun MutableMethod.filterResultOf(call: Int) {
            val move = getInstruction(call + 1)
            if (move.opcode != Opcode.MOVE_RESULT_OBJECT) throw PatchException("Speedtest: unexpected card list shape in $name")
            val reg = (move as OneRegisterInstruction).registerA
            addInstructions(call + 2, "invoke-static/range { v$reg .. v$reg }, $filter\nmove-result-object v$reg")
        }

        // Default order: the manager's own no-arg List builder, called from its constructor.
        init.method.filterResultOf(
            init.method.instructions.indexOfFirst { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
                insn.opcode == Opcode.INVOKE_DIRECT && ref?.definingClass == manager.type &&
                    ref.returnType == "Ljava/util/List;" && ref.parameterTypes.isEmpty()
            }.takeIf { it >= 0 } ?: throw PatchException("Speedtest: default card order not found"),
        )

        // Remote order.
        CardOrderConfigCollectorFingerprint.logMatch.let { it.method.filterResultOf(it.instructionMatches.first().index) }
    }
}
