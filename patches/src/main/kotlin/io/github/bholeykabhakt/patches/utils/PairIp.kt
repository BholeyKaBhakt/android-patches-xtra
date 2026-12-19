package io.github.bholeykabhakt.patches.utils

import app.morphe.patcher.patch.Compatibility
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.mutableClassDefByOrNull
import app.morphe.patcher.patch.patch
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod.Companion.toMutable
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcodes
import com.android.tools.smali.dexlib2.dexbacked.DexBackedDexFile
import com.android.tools.smali.dexlib2.immutable.ImmutableMethod
import com.android.tools.smali.dexlib2.immutable.ImmutableMethodImplementation
import java.util.Base64

// Static de-PairIP: gut the native VM, then bake back what it would have done at runtime, from data bundled
// for the one supported build: the strings its startup program fills and, where it virtualized real methods,
// their restored bodies. The older data format instead ships the hidden code as an extension.

private const val SIGNATURE_CHECK = "Lcom/pairip/SignatureCheck;"
private const val VM_RUNNER = "Lcom/pairip/VMRunner;"
private const val STARTUP_LAUNCHER = "Lcom/pairip/StartupLauncher;"

/** The license-check entry that force-finishes a re-signed install; pass to [pairIpVmPatch] when present. */
const val PAIRIP_LICENSE_CHECK = "Lcom/pairip/licensecheck/LicenseClient;"

/**
 * Nameless dependency that de-PairIPs [compatibility]'s app from its data under `/<app>/`:
 * `depairip_strings.tsv`, plus `depairip_ported.dex` or (older format) `depairip_methods.tsv` with
 * `extensions/<app>depairip.mpe`.
 */
fun pairIpVmPatch(compatibility: Compatibility, app: String, vararg extraNoOps: Pair<String, String>) = patch {
    compatibleWith(compatibility)
    val extension = "extensions/${app}depairip.mpe"
    if (hasPairIpResource(extension)) extendWith(extension)
    execute {
        gutPairIpVm(*extraNoOps)
        restorePairIpHolders(app)
        if (hasPairIpResource("$app/depairip_ported.dex")) restorePortedMethods(app)
    }
}

private fun pairIpResource(path: String) = object {}.javaClass.getResourceAsStream("/$path")

private fun hasPairIpResource(path: String) = object {}.javaClass.getResource("/$path") != null

/**
 * Neutralise the VM and its re-sign check:
 *   - `SignatureCheck.verifyIntegrity` → no-op (re-sign check)
 *   - `VMRunner.<clinit>` → no-op (never loads `libpairipcore`)
 *   - `VMRunner.invoke` → null (dispatch into the VM)
 *   - `StartupLauncher.launch` → no-op (the startup program that fills the holder tables)
 * plus any app-specific [extraNoOps] (`class to method`).
 */
fun gutPairIpVm(vararg extraNoOps: Pair<String, String>) {
    mutableClassDefBy(SIGNATURE_CHECK).method("verifyIntegrity").returnEarly()

    val vmRunner = mutableClassDefBy(VM_RUNNER)
    vmRunner.method("<clinit>").returnEarly()
    vmRunner.method("invoke").returnEarly()

    mutableClassDefBy(STARTUP_LAUNCHER).method("launch").returnEarly()

    for ((classDescriptor, methodName) in extraNoOps) {
        mutableClassDefBy(classDescriptor).method(methodName).returnEarly()
    }
}

/**
 * Bake back the tables the gutted VM would have filled:
 *   - `depairip_strings.tsv`: `@<holder>` then `field<TAB>value` → a `const-string`/`sput-object` `<clinit>`
 *   - `depairip_methods.tsv`: `<holder><TAB><registers><TAB>base64(<clinit>)` → injected verbatim
 *     (reflect `Method`s into the de-virtualized `$c` classes from the `.mpe`)
 * Fails if a holder is missing, already has a `<clinit>` or lacks a listed field (the data is for
 * another build).
 */
fun restorePairIpHolders(resourceDir: String) {
    fun resource(name: String) =
        pairIpResource("$resourceDir/$name")?.bufferedReader()?.readText()
            ?: error("de-PairIP resource missing: /$resourceDir/$name")

    // Synthesise the missing static initialiser on a holder and inject `body`.
    fun bakeClinit(type: String, registerCount: Int, body: String, stringFields: List<String> = emptyList()) {
        val holder = mutableClassDefByOrNull(type)
            ?: error("de-PairIP: holder $type not found (version mismatch?)")
        if (holder.methods.any { it.name == "<clinit>" }) {
            error("de-PairIP: $type unexpectedly already has a <clinit>")
        }
        stringFields.firstOrNull { f -> holder.fields.none { it.name == f && it.type == "Ljava/lang/String;" } }
            ?.let { error("de-PairIP: $type has no String field $it (version mismatch?)") }
        val clinit = ImmutableMethod(
            type, "<clinit>", emptyList(), "V",
            AccessFlags.STATIC.value or AccessFlags.CONSTRUCTOR.value,
            null, null,
            ImmutableMethodImplementation(registerCount, emptyList(), null, null),
        ).toMutable()
        holder.methods.add(clinit)
        clinit.addInstructions(0, body)
    }

    var baked = 0

    // String-only holders: generate const-string/sput-object from the grouped table.
    var type: String? = null
    val body = StringBuilder()
    val fields = mutableListOf<String>()
    fun flushStrings() {
        val t = type ?: return
        body.append("return-void")
        bakeClinit(t, 1, body.toString(), fields.toList())
        body.setLength(0)
        fields.clear()
        baked++
    }
    resource("depairip_strings.tsv").lineSequence()
        .filter { it.isNotBlank() }
        .forEach { line ->
            if (line.startsWith("@")) {
                flushStrings()
                type = line.substring(1)
            } else {
                val tab = line.indexOf('\t')
                val field = line.substring(0, tab)
                val value = line.substring(tab + 1)
                fields += field
                body.append("const-string v0, \"").append(value).append("\"\n")
                    .append("sput-object v0, ").append(type).append("->")
                    .append(field).append(":Ljava/lang/String;\n")
            }
        }
    flushStrings()

    // Reflect-Method holders: inject the recorded <clinit> verbatim (builds without method extraction have none).
    (pairIpResource("$resourceDir/depairip_methods.tsv")?.bufferedReader()?.readText() ?: "").lineSequence()
        .filter { it.isNotBlank() }
        .forEach { line ->
            val (t, registerCount, b64) = line.split('\t', limit = 3)
            bakeClinit(t, registerCount.toInt(), String(Base64.getDecoder().decode(b64)))
            baked++
        }

    if (baked == 0) error("de-PairIP: no holder data baked")
}

/**
 * Bring back the bodies of methods PairIP virtualized, from `depairip_ported.dex`: one class per app class,
 * holding the restored bodies plus any helpers they call. A method that exists in the app gets its
 * implementation replaced (its flags and annotations stay); any other is added.
 */
fun restorePortedMethods(resourceDir: String) {
    val bytes = pairIpResource("$resourceDir/depairip_ported.dex")?.readBytes()
        ?: error("de-PairIP resource missing: /$resourceDir/depairip_ported.dex")
    val dex = DexBackedDexFile(Opcodes.getDefault(), java.nio.ByteBuffer.wrap(bytes))
    var replaced = 0
    for (shadow in dex.classes) {
        val target = mutableClassDefByOrNull(shadow.type)
            ?: error("de-PairIP: ported class ${shadow.type} not found (version mismatch?)")
        for (method in shadow.methods) {
            val impl = method.implementation ?: continue
            val params = method.parameterTypes.map { it.toString() }
            val original = target.methods.firstOrNull {
                it.name == method.name && it.returnType == method.returnType &&
                    it.parameterTypes.map { p -> p.toString() } == params
            }
            val restored = ImmutableMethod(
                target.type, method.name, original?.parameters ?: method.parameters, method.returnType,
                original?.accessFlags ?: method.accessFlags, original?.annotations ?: method.annotations,
                original?.hiddenApiRestrictions ?: method.hiddenApiRestrictions,
                ImmutableMethodImplementation.of(impl),
            ).toMutable()
            if (original != null) {
                target.methods.remove(original)
                replaced++
            }
            target.methods.add(restored)
        }
    }
    if (replaced == 0) error("de-PairIP: no virtualized method was restored")
}
