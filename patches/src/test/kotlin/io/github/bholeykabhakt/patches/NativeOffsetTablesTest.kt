package io.github.bholeykabhakt.patches

import app.morphe.patcher.patch.Compatibility
import io.github.bholeykabhakt.patches.cosmicwatch.COSMIC_WATCH_PRO_PATCHES
import io.github.bholeykabhakt.patches.cosmicwatch.COSMIC_WATCH_TELEMETRY_SITES
import io.github.bholeykabhakt.patches.skytonight.SKY_TONIGHT_PREMIUM_PATCHES
import io.github.bholeykabhakt.patches.skytonight.SKY_TONIGHT_TELEMETRY_SITES
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_COSMIC_WATCH
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_SKY_TONIGHT
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_SOLAR_WALK_2
import io.github.bholeykabhakt.patches.shared.Constants.COMPATIBILITY_STAR_WALK_2
import io.github.bholeykabhakt.patches.solarwalk2.SOLAR_WALK_2_AD_SITES
import io.github.bholeykabhakt.patches.solarwalk2.SOLAR_WALK_2_PREMIUM_PATCHES
import io.github.bholeykabhakt.patches.starwalk2.STAR_WALK_2_PREMIUM_PATCHES
import io.github.bholeykabhakt.patches.starwalk2.STAR_WALK_2_TELEMETRY_SITES
import io.github.bholeykabhakt.patches.utils.BinaryPatch
import io.github.bholeykabhakt.patches.utils.applyBinaryPatches
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Self-consistency of every per-build native offset table: applied to a synthetic library that
 * holds exactly the expected words, each table must write exactly its replacements, touch nothing
 * else, be idempotent, and never overlap two sites. (Matching the real APK is checked at patch time.)
 * Each table covers exactly the builds its app's targets name by version code.
 */
class NativeOffsetTablesTest {
    private val tables: Map<String, Pair<Map<Int, List<BinaryPatch>>, Compatibility>> = mapOf(
        "Star Walk 2 premium" to (STAR_WALK_2_PREMIUM_PATCHES to COMPATIBILITY_STAR_WALK_2),
        "Star Walk 2 telemetry" to (STAR_WALK_2_TELEMETRY_SITES to COMPATIBILITY_STAR_WALK_2),
        "Sky Tonight premium" to (SKY_TONIGHT_PREMIUM_PATCHES to COMPATIBILITY_SKY_TONIGHT),
        "Sky Tonight telemetry" to (SKY_TONIGHT_TELEMETRY_SITES to COMPATIBILITY_SKY_TONIGHT),
        "Solar Walk 2 premium" to (SOLAR_WALK_2_PREMIUM_PATCHES to COMPATIBILITY_SOLAR_WALK_2),
        "Solar Walk 2 ads" to (SOLAR_WALK_2_AD_SITES to COMPATIBILITY_SOLAR_WALK_2),
        "Cosmic Watch pro" to (COSMIC_WATCH_PRO_PATCHES to COMPATIBILITY_COSMIC_WATCH),
        "Cosmic Watch telemetry" to (COSMIC_WATCH_TELEMETRY_SITES to COMPATIBILITY_COSMIC_WATCH),
    )

    @Test
    fun `every table covers exactly its app's builds`() {
        for ((table, entry) in tables) {
            val (byBuild, compat) = entry
            val targets = compat.targets.filter { it.version != null }
            assertTrue(targets.all { !it.versionCodes.isNullOrEmpty() }, "$table: every target names its version code")
            val codes = targets.flatMap { it.versionCodes!!.values }.toSet()
            assertEquals(codes, byBuild.keys, "$table: builds in the table vs the targets")
        }
    }

    private fun span(p: BinaryPatch) = p.offset until p.offset + 4 * maxOf(p.expected.size, p.replacement.size)

    @Test
    fun `every table applies exactly its replacements`() {
        for ((table, entry) in tables) for ((code, patches) in entry.first) {
            val label = "$table build $code"
            val size = patches.maxOf { span(it).last } + 1 + 64
            val bytes = ByteArray(size) { 0x5A }
            val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
            patches.forEach { p -> p.expected.forEachIndexed { i, w -> buf.putInt(p.offset + i * 4, w) } }

            val expected = bytes.copyOf()
            val expectedBuf = ByteBuffer.wrap(expected).order(ByteOrder.LITTLE_ENDIAN)
            patches.forEach { p -> p.replacement.forEachIndexed { i, w -> expectedBuf.putInt(p.offset + i * 4, w) } }

            assertEquals(patches.size, bytes.applyBinaryPatches(patches, label), "$label: sites written")
            assertContentEquals(expected, bytes, "$label: only the declared words may change")
            assertEquals(0, bytes.applyBinaryPatches(patches, label), "$label: idempotent")
        }
    }

    @Test
    fun `no table has overlapping sites`() {
        for ((table, entry) in tables) for ((code, patches) in entry.first) {
            val sorted = patches.sortedBy { it.offset }
            sorted.zipWithNext { a, b ->
                assertTrue(span(a).last < b.offset, "$table build $code: ${a.label} overlaps ${b.label}")
            }
        }
    }
}
