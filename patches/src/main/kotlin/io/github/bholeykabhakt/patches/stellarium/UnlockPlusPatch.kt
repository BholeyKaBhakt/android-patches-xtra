package io.github.bholeykabhakt.patches.stellarium

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import io.github.bholeykabhakt.patches.all.disableanalytics.disableAnalyticsPatch
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_STELLARIUM
import io.github.bholeykabhakt.patches.utils.Arm64
import io.github.bholeykabhakt.patches.utils.BinaryPatch
import io.github.bholeykabhakt.patches.utils.Elf64
import io.github.bholeykabhakt.patches.utils.patchNativeLibrary

/**
 * Stellarium Mobile (Qt6 / C++): unlocks Plus in the arm64 engine library. Sites are found by their
 * exported symbols (class `StelAPI` up to 1.16.x, `SweEngine` from 1.17.0), so new releases need no offsets:
 *  - `getHasFeaturePLUS` / `hasValidLicense` → `MOV X0,X8 ; MOV W1,#1 ; B QVariant::QVariant(bool)`;
 *  - `getAppVariant`'s `LDRB ; CBZ` to the "free" arm is NOP-ed so it reports "plus";
 *  - 1.17.0+: license.c's recompute takes its (release-dead) debug-unlock branch, i.e. the Plus path.
 */

private const val LIB_PATH = "lib/arm64-v8a/libstellarium-mobile-plus_arm64-v8a.so"

private const val MOV_X0_X8 = 0xAA0803E0.toInt()      // MOV X0, X8
private const val MOV_W1_1 = 0x52800021                // MOV W1, #1

private const val QVARIANT_BOOL = "_ZN8QVariantC1Eb"

// Mangled method suffixes; the class part is one of [API_CLASSES].
private const val HAS_FEATURE_PLUS = "17getHasFeaturePLUSEv"
private const val HAS_VALID_LICENSE = "15hasValidLicenseEv"
private const val APP_VARIANT = "13getAppVariantEv"
private val API_CLASSES = listOf("StelAPI", "SweEngine")

private const val SET_ENTITLEMENT = "swe_license_set_entitlement"
private const val SET_PURCHASES_JSON = "swe_license_set_purchases_json"

/** `TBNZ Wt, #31, label`. */
private fun isTbnzSignW(insn: Int) = insn and 0xFFF80000.toInt() == 0x37F80000

/** `B label` (not `BL`). */
private fun isB(insn: Int) = insn and 0xFC000000.toInt() == 0x14000000

/** `<class>::<method>() const` under whichever class name this build exports. */
private fun Elf64.apiMethod(method: String): Elf64.Symbol =
    API_CLASSES.firstNotNullOfOrNull { cls -> symbol("_ZNK${cls.length}$cls$method") }
        ?: throw PatchException("Stellarium: no ${API_CLASSES.joinToString("/")}::$method export")

private val Elf64.Symbol.label get() = name.removePrefix("_ZNK").let { m ->
    val len = m.takeWhile(Char::isDigit)
    m.substring(len.length, len.length + len.toInt())
}

/** Entry → tail-call returning `QVariant(true)`, after proving the getter returns a QVariant via x8. */
private fun Elf64.returnQVariantTrue(method: String, ctor: Long): BinaryPatch {
    val fn = apiMethod(method)
    val pcs = addresses(fn)
    if (pcs.none { Arm64.branchTarget(it, word(it)) == ctor }) {
        throw PatchException("Stellarium: ${fn.name} no longer builds a QVariant(bool)")
    }
    // MOV Xd, X8 (ORR Xd, XZR, X8) — the sret buffer is consumed, so the return is a QVariant.
    if (pcs.none { word(it) and 0xFFFFFFE0.toInt() == MOV_X0_X8 }) {
        throw PatchException("Stellarium: ${fn.name} does not return through x8")
    }
    val entry = fn.vaddr
    return BinaryPatch(
        "${fn.label}::${method.dropWhile(Char::isDigit).removeSuffix("Ev")}()", fileOffset(entry),
        expected = intArrayOf(word(entry), word(entry + 4), word(entry + 8)),
        replacement = intArrayOf(MOV_X0_X8, MOV_W1_1, Arm64.b(pc = (entry + 8).toInt(), target = ctor.toInt())),
    )
}

/** `LDRB Wn, [..] ; CBZ Wn, <free>` → NOP the CBZ, after checking its target loads "free". */
private fun Elf64.forcePlusVariant(): BinaryPatch {
    val fn = apiMethod(APP_VARIANT)
    val pcs = addresses(fn)
    val cbz = pcs.zipWithNext().firstOrNull { (prev, pc) ->
        val ldrb = word(prev)
        val insn = word(pc)
        Arm64.isLdrbW(ldrb) && Arm64.isCbzW(insn) && Arm64.rt(ldrb) == Arm64.rt(insn) &&
            loadsString(Arm64.cbTarget(pc, insn)) == "free"
    }?.second
        // Already patched: the flag load is followed by our NOP. Only accepted as the single such pair
        // in a function that still loads "free", which keeps an unrelated NOP from passing as patched.
        ?: pcs.zipWithNext().filter { (prev, pc) -> Arm64.isLdrbW(word(prev)) && word(pc) == Arm64.NOP }
            .singleOrNull()?.second?.takeIf { pcs.any { loadsString(it) == "free" } }
        ?: throw PatchException("Stellarium: getAppVariant() flag branch not found")
    return BinaryPatch("${fn.label}::getAppVariant() force plus", fileOffset(cbz), intArrayOf(word(cbz)), intArrayOf(Arm64.NOP))
}

/** Unconditional `B` targets in [fn] (tail jumps). */
private fun Elf64.tailJumps(fn: Elf64.Symbol): Set<Long> =
    addresses(fn).filter { isB(word(it)) }.mapNotNull { Arm64.branchTarget(it, word(it)) }.toSet()

/**
 * license.c recompute (1.17.0+, else null), a tail-jump target of both setters:
 * `LDRB Wn, [debug_unlock] ; CBZ Wn, <entitlement path>` → NOP the CBZ. The target must open with the
 * entitlement sign test (`TBNZ #31`) and the fall-through (Plus path) look up "stars".
 */
private fun Elf64.forcePlusRecompute(): BinaryPatch? {
    val setEntitlement = symbol(SET_ENTITLEMENT) ?: return null
    val setPurchases = requireSymbol(SET_PURCHASES_JSON)
    val cbz = (tailJumps(setEntitlement) intersect tailJumps(setPurchases)).mapNotNull(::debugUnlockCbz)
        .singleOrNull() ?: throw PatchException("Stellarium: license recompute debug-unlock branch not found")
    return BinaryPatch("license.c recompute: force Plus", fileOffset(cbz), intArrayOf(word(cbz)), intArrayOf(Arm64.NOP))
}

private fun Elf64.debugUnlockCbz(fn: Long): Long? {
    val head = (0 until 16).map { fn + it * 4L }
    fun plusPathFollows(pc: Long) = (1..8).any { loadsString(pc + it * 4L) == "stars" }
    return head.zipWithNext().firstOrNull { (prev, pc) ->
        val ldrb = word(prev)
        val insn = word(pc)
        Arm64.isLdrbW(ldrb) && Arm64.isCbzW(insn) && Arm64.rt(ldrb) == Arm64.rt(insn) &&
            (0 until 3).any { isTbnzSignW(word(Arm64.cbTarget(pc, insn) + it * 4L)) } && plusPathFollows(pc)
    }?.second
        // Already patched.
        ?: head.zipWithNext().filter { (prev, pc) -> Arm64.isLdrbW(word(prev)) && word(pc) == Arm64.NOP }
            .singleOrNull()?.second?.takeIf(::plusPathFollows)
}

private fun Elf64.loadsString(pc: Long): String? {
    val adrp = word(pc)
    val add = word(pc + 4)
    if (!Arm64.isAdrp(adrp) || !Arm64.isAddImmX(add)) return null
    return runCatching { string(Arm64.adrpTarget(pc, adrp) + Arm64.addImm(add)) }.getOrNull()
}

internal fun stellariumPlusPatches(lib: ByteArray): List<BinaryPatch> {
    val elf = Elf64(lib)
    val ctor = elf.pltStub(QVARIANT_BOOL) ?: throw PatchException("Stellarium: QVariant(bool) import not found")
    return listOfNotNull(
        elf.returnQVariantTrue(HAS_FEATURE_PLUS, ctor),
        elf.returnQVariantTrue(HAS_VALID_LICENSE, ctor),
        elf.forcePlusVariant(),
        elf.forcePlusRecompute(),
    )
}

@Suppress("unused")
val unlockPlusPatch = patch(
    name = "Unlock Plus",
) {
    compatibleWith(COMPATIBILITY_STELLARIUM)

    dependsOn(disableAnalyticsPatch)

    execute {
        patchNativeLibrary(LIB_PATH, "Stellarium", "Stellarium library layout changed", ::stellariumPlusPatches)
    }
}
