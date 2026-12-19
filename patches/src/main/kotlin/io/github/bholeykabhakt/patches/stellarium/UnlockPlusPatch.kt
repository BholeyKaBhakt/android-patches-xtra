package io.github.bholeykabhakt.patches.stellarium

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import io.github.bholeykabhakt.patches.all.disableanalytics.disableAnalyticsPatch
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_STELLARIUM
import io.github.bholeykabhakt.patches.utils.Arm64
import io.github.bholeykabhakt.patches.utils.BinaryPatch
import io.github.bholeykabhakt.patches.utils.Elf64
import io.github.bholeykabhakt.patches.utils.patchNativeLibrary

/** Unlocks Plus in the arm64 engine. Sites are found by exported symbols (`StelAPI` up to 1.16.x, `SweEngine` from 1.17.0). */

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

// Play Asset Delivery's native API, as the engine imports it.
private const val PACK_LOCATION = "AssetPackManager_getAssetPackLocation"
private const val PACK_STORAGE = "AssetPackLocation_getStorageMethod"
private const val PACK_REQUEST_INFO = "AssetPackManager_requestInfo"

private const val CMP_W0_1 = 0x7100041F // CMP W0, #1
private const val SET_PURCHASES_JSON = "swe_license_set_purchases_json"

private const val ATTEST_POLL = "_ZN13StelApiAttest4pollEv"

// Exported by builds that have the site, so its absence there fails instead of skipping.
private const val SWE_ENGINE_MARKER = "_ZNK9SweEngine$HAS_FEATURE_PLUS"
private val ATTEST_MARKERS = listOf("_ZN13StelApiAttest16staticMetaObjectE", "stel_api_attest_status")

/** `TBNZ Wt, #31, label`. */
private fun isTbnzSignW(insn: Int) = insn and 0xFFF80000.toInt() == 0x37F80000

/** `B label` (not `BL`). */
private fun isB(insn: Int) = insn and 0xFC000000.toInt() == 0x14000000

/** `CBZ Xt, label` (64-bit). */
private fun isCbzX(insn: Int) = insn and 0xFF000000.toInt() == 0xB4000000.toInt()

/** `MOV Wd, WZR`. */
private fun isMovWZero(insn: Int) = insn and 0xFFFFFFE0.toInt() == 0x2A1F03E0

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
        ?: pcs.zipWithNext().filter { (prev, pc) -> Arm64.isLdrbW(word(prev)) && word(pc) == Arm64.NOP }
            .singleOrNull()?.second?.takeIf { pcs.any { loadsString(it) == "free" } }
        ?: throw PatchException("Stellarium: getAppVariant() flag branch not found")
    return BinaryPatch("${fn.label}::getAppVariant() force plus", fileOffset(cbz), intArrayOf(word(cbz)), intArrayOf(Arm64.NOP))
}

/** Unconditional `B` targets in [fn] (tail jumps). */
private fun Elf64.tailJumps(fn: Elf64.Symbol): Set<Long> =
    addresses(fn).filter { isB(word(it)) }.mapNotNull { Arm64.branchTarget(it, word(it)) }.toSet()

/** license.c recompute (1.17.0+): NOP the debug-unlock CBZ so it takes the Plus path. */
private fun Elf64.forcePlusRecompute(): BinaryPatch? {
    val setEntitlement = symbol(SET_ENTITLEMENT)
        ?: if (symbol(SWE_ENGINE_MARKER) == null) return null
        else throw PatchException("Stellarium: SweEngine build without $SET_ENTITLEMENT")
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

/** 1.17.0+: `StelApiAttest::poll` always takes its "not set up" branch, so the status reads None. */
private fun Elf64.hideAttestWarning(): BinaryPatch? {
    val fn = symbol(ATTEST_POLL)
        ?: if (ATTEST_MARKERS.none { symbol(it) != null }) return null
        else throw PatchException("Stellarium: StelApiAttest::poll is not exported")
    val head = addresses(fn).take(16)
    fun reportsNone(target: Long) = (0 until 3).any { isMovWZero(word(target + it * 4L)) }
    val pc = head.firstOrNull { val insn = word(it); isCbzX(insn) && reportsNone(Arm64.cbTarget(it, insn)) }
        // Already patched.
        ?: head.firstOrNull { val insn = word(it); isB(insn) && reportsNone(Arm64.branchTarget(it, insn)!!) }
        ?: throw PatchException("Stellarium: StelApiAttest::poll status branch not found")
    val target = Arm64.branchTarget(pc, word(pc)) ?: Arm64.cbTarget(pc, word(pc))
    return BinaryPatch(
        "StelApiAttest::poll: report None", fileOffset(pc),
        expected = intArrayOf(word(pc)), replacement = intArrayOf(Arm64.b(pc.toInt(), target.toInt())),
    )
}

private fun Elf64.loadsString(pc: Long): String? {
    val adrp = word(pc)
    val add = word(pc + 4)
    if (!Arm64.isAdrp(adrp) || !Arm64.isAddImmX(add)) return null
    return runCatching { string(Arm64.adrpTarget(pc, adrp) + Arm64.addImm(add)) }.getOrNull()
}

/** Never asks Play for the extended pack: `ask` becomes a `B` to the function's epilogue. */
private fun Elf64.skipPlayPackRequest(): BinaryPatch {
    fun stub(name: String) = pltStub(name) ?: throw PatchException("Stellarium: $name import not found")
    val location = stub(PACK_LOCATION)
    val storage = stub(PACK_STORAGE)
    val requestInfo = stub(PACK_REQUEST_INFO)
    val text = section(".text") ?: throw PatchException("Stellarium: library has no .text")
    val sites = (text.first until text.last - 16 step 4)
        .mapNotNull { packRequest(it, location, storage, requestInfo) }
    val (ask, exit) = sites.singleOrNull()
        ?: throw PatchException("Stellarium: data-pack request not found (${sites.size} candidates)")
    return BinaryPatch(
        "data pack: skip the Play request", fileOffset(ask),
        expected = intArrayOf(word(ask)), replacement = intArrayOf(Arm64.b(ask.toInt(), exit.toInt())),
    )
}

/** For a `BL getAssetPackLocation` at [pc] that opens the pack setup: its `ask` block and the epilogue. */
private fun Elf64.packRequest(pc: Long, location: Long, storage: Long, requestInfo: Long): Pair<Long, Long>? {
    fun calls(at: Long, target: Long) = word(at).let { Arm64.isBl(it) && Arm64.branchTarget(at, it) == target }
    if (!calls(pc, location)) return null
    val cbnz = word(pc + 4)
    if (!Arm64.isCbnzW(cbnz)) return null
    val ask = Arm64.cbTarget(pc + 4, cbnz)
    val getStorage = (2..5).map { pc + it * 4L }.firstOrNull { calls(it, storage) } ?: return null
    if (word(getStorage + 4) != CMP_W0_1 || !Arm64.isBLs(word(getStorage + 8)) || ask != getStorage + 12) return null
    val request = (0..6).map { ask + it * 4L }.firstOrNull { calls(it, requestInfo) } ?: return null
    val exit = (1..128).map { request + it * 4L }.firstOrNull(::isStackGuardCheck) ?: return null
    return ask to exit
}

/** `LDR Xa, [Xg, #0x28] ; LDUR Xb, [X29, #-8] ; CMP Xa, Xb`: the stack-protector check that opens an epilogue. */
private fun Elf64.isStackGuardCheck(pc: Long): Boolean {
    val ldr = word(pc)
    val ldur = word(pc + 4)
    return ldr and 0xFFFFFC00.toInt() == 0xF9401400.toInt() && ldur and 0xFFFFFFE0.toInt() == 0xF85F83A0.toInt() &&
        word(pc + 8) == 0xEB00001F.toInt() or (Arm64.rt(ldur) shl 16) or (Arm64.rt(ldr) shl 5)
}

internal fun stellariumPlusPatches(lib: ByteArray): List<BinaryPatch> {
    val elf = Elf64(lib)
    val ctor = elf.pltStub(QVARIANT_BOOL) ?: throw PatchException("Stellarium: QVariant(bool) import not found")
    return listOfNotNull(
        elf.returnQVariantTrue(HAS_FEATURE_PLUS, ctor),
        elf.returnQVariantTrue(HAS_VALID_LICENSE, ctor),
        elf.forcePlusVariant(),
        elf.forcePlusRecompute(),
        elf.skipPlayPackRequest(),
        elf.hideAttestWarning(),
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
