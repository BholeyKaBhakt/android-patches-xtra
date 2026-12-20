package io.github.bholeykabhakt.patches.utils

import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.packageMetadata
import app.morphe.patcher.patch.resourceFile
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Byte-level patching of native libraries; each site asserts its expected words first. */

/** ARM64 instruction encodings (little-endian words) shared by native patches. */
object Arm64 {
    const val RET = 0xD65F03C0.toInt()
    const val NOP = 0xD503201F.toInt()
    const val MOV_W0_0 = 0x52800000
    const val MOV_W0_1 = 0x52800020
    const val PACIASP = 0xD503233F.toInt()        // PACIASP (function entry with pointer authentication)
    const val STR_X30_SP_M20 = 0xF81E0FFE.toInt() // STR X30, [SP, #-0x20]!

    private const val B_OPCODE = 0x14000000

    /** `B target` placed at [pc] (imm26, ±128 MB). */
    fun b(pc: Int, target: Int): Int {
        val byteOffset = target - pc
        if (byteOffset % 4 != 0) {
            throw PatchException("B target not 4-byte aligned (pc=${pc.hex()} target=${target.hex()})")
        }
        val wordOffset = byteOffset shr 2
        if (wordOffset !in -(1 shl 25) until (1 shl 25)) {
            throw PatchException("B target out of ±128MB range (pc=${pc.hex()} target=${target.hex()})")
        }
        return B_OPCODE or (wordOffset and 0x03FFFFFF)
    }

    fun isAdrp(insn: Int) = insn and 0x9F000000.toInt() == 0x90000000.toInt()

    fun adrpTarget(pc: Long, insn: Int): Long {
        val imm = ((insn ushr 29) and 0x3) or (((insn ushr 5) and 0x7FFFF) shl 2)
        val signed = (imm shl 11) shr 11 // sign-extend 21 bits
        return (pc and 0xFFFL.inv()) + (signed.toLong() shl 12)
    }

    /** `ADD Xd, Xn, #imm12` (64-bit, no shift). */
    fun isAddImmX(insn: Int) = insn and 0xFFC00000.toInt() == 0x91000000.toInt()

    fun addImm(insn: Int) = ((insn ushr 10) and 0xFFF).toLong()

    /** `LDR Xt, [Xn, #imm]` (64-bit, unsigned offset). */
    fun isLdrX64(insn: Int) = insn and 0xFFC00000.toInt() == 0xF9400000.toInt()

    fun ldrX64Offset(insn: Int) = ((insn ushr 10) and 0xFFF).toLong() * 8

    /** `B` / `BL` target, or null for any other instruction. */
    fun branchTarget(pc: Long, insn: Int): Long? {
        if (insn and 0x7C000000 != 0x14000000) return null
        val imm = (insn shl 6) shr 6 // sign-extend 26 bits
        return pc + imm.toLong() * 4
    }

    /** `BL label`. */
    fun isBl(insn: Int) = insn and 0xFC000000.toInt() == 0x94000000.toInt()

    /** `CBZ Wt, label` (32-bit). */
    fun isCbzW(insn: Int) = insn and 0xFF000000.toInt() == 0x34000000

    /** `CBNZ Wt, label` (32-bit). */
    fun isCbnzW(insn: Int) = insn and 0xFF000000.toInt() == 0x35000000

    /** `B.LS label`. */
    fun isBLs(insn: Int) = insn and 0xFF00001F.toInt() == 0x54000009

    fun cbTarget(pc: Long, insn: Int): Long {
        val imm = (insn shl 8) shr 13 // sign-extend imm19 at [23:5]
        return pc + imm.toLong() * 4
    }

    /** `LDRB Wt, [Xn, #imm]` (unsigned offset). */
    fun isLdrbW(insn: Int) = insn and 0xFFC00000.toInt() == 0x39400000

    fun rt(insn: Int) = insn and 0x1F
}

/** Replace the words at [offset] with [replacement] if [expected] is there (lengths may differ). */
class BinaryPatch(
    val label: String,
    val offset: Int,
    val expected: IntArray,
    val replacement: IntArray,
) {
    init {
        require(offset >= 0 && offset % 4 == 0) { "$label: offset ${offset.hex()} is not word-aligned" }
        require(expected.isNotEmpty() && replacement.isNotEmpty()) { "$label: empty expected/replacement" }
    }
}

/** Overwrite a function head with `RET`; only safe before any callee-saved push. */
fun retHead(label: String, offset: Int, vararg prologue: Int) =
    BinaryPatch(label, offset, prologue, intArrayOf(Arm64.RET))

/**
 * Already applied: the replacement is in place and the words past it still hold the rest of
 * [BinaryPatch.expected] (writing never touches them). Checking that tail too means a stale offset
 * that happens to hold the replacement, such as a lone `RET`, fails instead of passing as done.
 */
private fun BinaryPatch.isAppliedIn(words: (offset: Int, count: Int) -> IntArray): Boolean {
    if (!words(offset, replacement.size).contentEquals(replacement)) return false
    val tail = expected.size - replacement.size
    return tail <= 0 || words(offset + replacement.size * 4, tail).contentEquals(expected.copyOfRange(replacement.size, expected.size))
}

/** Idempotent; validates every site before writing any. Returns the number of sites written. */
fun ByteArray.applyBinaryPatches(patches: List<BinaryPatch>, staleHint: String): Int {
    val buffer = ByteBuffer.wrap(this).order(ByteOrder.LITTLE_ENDIAN)
    fun words(offset: Int, count: Int) = IntArray(count) { buffer.getInt(offset + it * 4) }

    val pending = patches.filter { p ->
        val span = maxOf(p.expected.size, p.replacement.size) * 4
        if (p.offset + span > size) {
            throw PatchException("${p.label} @ ${p.offset.hex()} is past the end of the library ($size bytes); $staleHint")
        }
        if (p.isAppliedIn(::words)) return@filter false
        val found = words(p.offset, p.expected.size)
        if (!found.contentEquals(p.expected)) {
            throw PatchException(
                "${p.label} @ ${p.offset.hex()}: expected ${p.expected.hexWords()}, " +
                        "found ${found.hexWords()}; $staleHint",
            )
        }
        true
    }
    pending.forEach { p -> p.replacement.forEachIndexed { i, w -> buffer.putInt(p.offset + i * 4, w) } }
    return pending.size
}

/**
 * Applies the sites [compute] derives from the native library at [path] (e.g. located by symbol);
 * [staleHint] ends the error when a site's expected words aren't there.
 */
fun patchNativeLibrary(path: String, appLabel: String, staleHint: String, compute: (ByteArray) -> List<BinaryPatch>) {
    val so = resourceFile(path)
    if (!so.exists()) throw PatchException("$path not found in $appLabel APK")
    val bytes = so.readBytes()
    if (bytes.applyBinaryPatches(compute(bytes), staleHint) > 0) {
        so.writeBytes(bytes)
    }
}

/** Applies [table]'s entry for the version being patched to the native library at [path]. */
fun patchNativeLibraryForVersion(path: String, appLabel: String, table: Map<String, List<BinaryPatch>>) {
    val version = packageMetadata.versionName
    val patches = table.forVersion(appLabel, version, "Add its offsets to the table.")
    patchNativeLibrary(path, appLabel, "the $appLabel v$version offset table is stale") { patches }
}

/**
 * Applies [table]'s entry for the build being patched, keyed by version code (one version name can
 * ship as several builds), to the native library at [path].
 */
fun patchNativeLibraryForBuild(path: String, appLabel: String, table: Map<Int, List<BinaryPatch>>) {
    val (name, code) = packageMetadata.versionName to packageMetadata.versionCode
    val patches = table.forBuild(appLabel, name, code)
    patchNativeLibrary(path, appLabel, "the $appLabel v$name ($code) offset table is stale") { patches }
}

/** The entry for [version], or a [PatchException] listing the supported versions and [howToAdd]. */
fun <T> Map<String, T>.forVersion(appLabel: String, version: String, howToAdd: String): T =
    this[version] ?: throw PatchException(
        "$appLabel version $version is not supported. Supported: ${keys.joinToString()}. $howToAdd",
    )

/** The entry for [versionCode] (its low 32 bits), or a [PatchException] listing the known builds. */
fun <T> Map<Int, T>.forBuild(appLabel: String, versionName: String, versionCode: String): T =
    this[versionCode.toLongOrNull()?.toInt()] ?: throw PatchException(
        "$appLabel v$versionName ($versionCode) is not a build this patch has offsets for " +
                "(known: ${keys.joinToString()}). Add its offsets to the table.",
    )

/**
 * Rewrites the native library at [path] with the delta in [deltaResource] (see [applyBinaryDelta]). A missing
 * library is skipped, as when the APK carries another ABI; one the delta wasn't made for fails.
 */
fun replaceNativeLibraryFromDelta(path: String, appLabel: String, deltaResource: String) {
    val so = resourceFile(path)
    if (!so.exists()) return
    val delta = object {}.javaClass.getResourceAsStream(deltaResource)?.use { it.readBytes() }
        ?: throw PatchException("$deltaResource is missing from the patches file")
    so.writeBytes(applyBinaryDelta(so.readBytes(), delta, "$appLabel $path"))
}

/**
 * Applies a binary delta: `MPDELTA1`, the sha256 of each input it accepts, the sha256
 * and length of the output, then `WRITE dst len bytes` / `COPY dst src len` (from the input) ops. The
 * output starts as the input, extended with zeros. Both digests are checked, so a wrong input or a
 * damaged delta fails instead of producing a broken library.
 */
fun applyBinaryDelta(input: ByteArray, delta: ByteArray, label: String): ByteArray {
    val d = deltaHeader(delta, label)
    val inputSha = sha256(input)
    val accepted = List(d.get().toInt() and 0xFF) { ByteArray(32).also(d::get) }
    if (accepted.none { it.contentEquals(inputSha) }) {
        throw PatchException("$label is not a build this patch knows (sha256 ${inputSha.toHex()})")
    }
    val outputSha = ByteArray(32).also(d::get)
    val output = input.copyOf(Math.toIntExact(d.getLong()))
    while (true) {
        when (val op = d.get().toInt()) {
            0 -> break
            1 -> {
                val dst = Math.toIntExact(d.getLong())
                d.get(output, dst, d.getInt())
            }
            2 -> {
                val dst = Math.toIntExact(d.getLong())
                val src = Math.toIntExact(d.getLong())
                System.arraycopy(input, src, output, dst, d.getInt())
            }
            else -> throw PatchException("$label: unknown delta op $op")
        }
    }
    if (!sha256(output).contentEquals(outputSha)) throw PatchException("$label: delta produced the wrong bytes")
    return output
}

private fun deltaHeader(delta: ByteArray, label: String): ByteBuffer {
    val d = ByteBuffer.wrap(delta).order(ByteOrder.LITTLE_ENDIAN)
    val magic = ByteArray(8).also(d::get)
    if (!magic.contentEquals("MPDELTA1".toByteArray())) throw PatchException("$label: not a binary delta")
    return d
}

private fun sha256(bytes: ByteArray) = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)

private fun ByteArray.toHex() = joinToString("") { "%02x".format(it) }

private fun Int.hex() = "0x" + toUInt().toString(16).uppercase()

private fun IntArray.hexWords() = joinToString(" ", "[", "]") { it.hex() }
