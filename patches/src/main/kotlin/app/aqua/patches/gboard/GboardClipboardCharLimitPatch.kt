package app.aqua.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstructions
import app.morphe.patcher.patch.classDefByOrNull
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val FLAG_NAME = "text_clip_item_char_limit"
private const val RUNTIME_CLASS =
    "Ldev/coloros17/gboard/extension/runtime/AquaClipboardRuntime;"

/**
 * Allows customizing Gboard's clipboard character limit (`text_clip_item_char_limit`)
 * dynamically from Aqua Settings without re-patching.
 */
@Suppress("unused")
val gboardClipboardCharLimitPatch = patch(
    name = "Clipboard Custom Character Limit",
    description = "Configure clip length, history expiry and preview lines in Aqua Settings where supported.",
    default = true,
) {
    compatibleWith(Constants.COMPATIBILITY_GBOARD)

    dependsOn(colorOs17SettingsResourcePatch)

    extendWith("extensions/coloros17-gboard.mpe")

    execute {
        var patchedCount = 0

        classDefForEach { classDef ->
            // Find the class that references the literal string "text_clip_item_char_limit".
            val flagFieldTargets = mutableSetOf<String>()
            for (method in classDef.methods) {
                val insns = method.implementation?.instructions?.toList() ?: continue
                for (i in insns.indices) {
                    val ins = insns[i]
                    if (ins.opcode == Opcode.CONST_STRING || ins.opcode == Opcode.CONST_STRING_JUMBO) {
                        val ref = (ins as? ReferenceInstruction)?.reference as? StringReference ?: continue
                        if (ref.string != FLAG_NAME) continue

                        // Look ahead for the sput-* storing the created flag object, or direct return.
                        val limit = minOf(insns.size, i + 16)
                        for (j in i + 1 until limit) {
                            val next = insns[j]
                            if (next.opcode == Opcode.CONST_STRING || next.opcode == Opcode.CONST_STRING_JUMBO) break
                            if (next.opcode == Opcode.SPUT_OBJECT) {
                                val fRef = (next as? ReferenceInstruction)?.reference?.toString()
                                if (fRef != null) flagFieldTargets.add(fRef)
                                break
                            }
                        }
                    }
                }
            }

            if (flagFieldTargets.isEmpty()) return@classDefForEach

            val mutableClass = mutableClassDefBy(classDef.type)
            // Hook any Long-returning getter method that reads the flag field directly or calls Long->longValue().
            for (method in mutableClass.methods) {
                if (method.returnType != "J") continue
                val insns = method.implementation?.instructions?.toList() ?: continue
                val returnIndices = insns.indices.filter { insns[it].opcode == Opcode.RETURN_WIDE }
                if (returnIndices.isEmpty()) continue

                val referencesFlagField = insns.any { ins ->
                    ins is ReferenceInstruction && ins.reference.toString() in flagFieldTargets
                }
                if (!referencesFlagField) continue

                returnIndices.asReversed().forEach { retIdx ->
                    val reg = (insns[retIdx] as? OneRegisterInstruction)?.registerA ?: return@forEach
                    method.addInstructions(
                        retIdx,
                        """
                            invoke-static/range {v$reg .. v${reg + 1}}, $RUNTIME_CLASS->resolveCharLimit(J)J
                            move-result-wide v$reg
                        """.trimIndent(),
                    )
                    patchedCount++
                }
            }
        }

        // Also check methods that return a boxed Long for the flag directly via `contains` of flag string.
        if (patchedCount == 0) {
            classDefForEach { classDef ->
                for (method in classDef.methods) {
                    if (method.returnType != "J") continue
                    val insns = method.implementation?.instructions?.toList() ?: continue
                    val hasFlag = insns.any { ins ->
                        ins is ReferenceInstruction &&
                            ins.reference is StringReference &&
                            (ins.reference as StringReference).string == FLAG_NAME
                    }
                    if (!hasFlag) continue

                    val mutableClass = mutableClassDefBy(classDef.type)
                    val mutableMethod = mutableClass.methods.firstOrNull {
                        it.name == method.name &&
                            it.returnType == method.returnType &&
                            it.parameterTypes.map { p -> p.toString() } == method.parameterTypes.map { p -> p.toString() }
                    } ?: continue
                    val returnIndices = insns.indices.filter { insns[it].opcode == Opcode.RETURN_WIDE }
                    returnIndices.asReversed().forEach { retIdx ->
                        val reg = (insns[retIdx] as? OneRegisterInstruction)?.registerA ?: return@forEach
                        mutableMethod.addInstructions(
                            retIdx,
                            """
                                invoke-static/range {v$reg .. v${reg + 1}}, $RUNTIME_CLASS->resolveCharLimit(J)J
                                move-result-wide v$reg
                            """.trimIndent(),
                        )
                        patchedCount++
                    }
                }
            }
        }


        // Check the clipboard-specific class shapes before using any obfuscated member.
        fun hasField(type: String, name: String, fieldType: String) =
            classDefByOrNull { it.type == type }?.fields?.any { it.name == name && it.type == fieldType } == true

        fun find(type: String, name: String, result: String, vararg params: String): MutableMethod? {
            if (classDefByOrNull { it.type == type } == null) return null
            return mutableClassDefBy(type).methods.singleOrNull {
                it.name == name && it.returnType == result && it.implementation != null &&
                    !AccessFlags.STATIC.isSet(it.accessFlags) &&
                    it.parameterTypes.map(CharSequence::toString) == params.toList()
            }
        }

        val runtime = mutableClassDefBy(RUNTIME_CLASS)
        fun enable(name: String) {
            runtime.methods.single { it.name == name }.replaceInstructions(0, "const/4 v0, 0x1\nreturn v0")
        }
        if (patchedCount > 0) enable("hasLength")

        val context = "Landroid/content/Context;"
        val keyboard = "Lcom/google/android/apps/inputmethod/libs/clipboard/ClipboardKeyboard;"
        val loader = find("Lfrc;", "call", "Ljava/lang/Object;")
        val prune = find("Lfsl;", "h", "V")
        if (loader != null && prune != null &&
            hasField("Lfrc;", "a", "Lfrd;") && hasField("Lfrd;", "b", context) &&
            hasField("Lfsl;", "b", context) && hasField("Lfsl;", "f", "Ljava/util/concurrent/atomic/AtomicInteger;") &&
            find("Lfsl;", "onPrimaryClipChanged", "V") != null
        ) {
            // Change only the duration, leaving Gboard's manual deletion, pin and capacity logic intact.
            val targets = listOf(loader, prune).mapNotNull { method ->
                val code = method.implementation!!.instructions.toList()
                val index = code.indices.singleOrNull { i ->
                    val op = code[i]
                    op.opcode in setOf(Opcode.CONST_WIDE_32, Opcode.CONST_WIDE) &&
                        (op as? WideLiteralInstruction)?.wideLiteral in listOf(3600000L, -3600000L)
                } ?: return@mapNotNull null
                Triple(method, index, (code[index] as OneRegisterInstruction).registerA)
            }
            if (targets.size == 2) {
                for ((method, index, reg) in targets) {
                    method.addInstructions(index + 1, """
                        invoke-static/range {v$reg .. v${reg + 1}}, $RUNTIME_CLASS->duration(J)J
                        move-result-wide v$reg
                    """.trimIndent())
                    method.addInstructions(0, "invoke-static/range {p0 .. p0}, $RUNTIME_CLASS->initOwner(Ljava/lang/Object;)V")
                }
                enable("hasRetention")
            }
        }

        val bind = find("Lfsc;", "p", "V", "Lku;", "I")
        if (bind != null && hasField(keyboard, "c", "Lfsc;") &&
            hasField("Lfsa;", "t", "Landroid/widget/TextView;") && hasField("Lfsc;", "e", context)) {
            val code = bind.implementation!!.instructions.toList()
            val exits = code.indices.filter { code[it].opcode == Opcode.RETURN_VOID }
            // Only use the incoming holder if the method never overwrites its register.
            val holder = bind.implementation!!.registerCount - 2
            if (exits.isNotEmpty() && code.none {
                    it.opcode.setsRegister() && (it as? OneRegisterInstruction)?.registerA == holder
                }) {
                for (index in exits.asReversed()) {
                    bind.addInstructions(index, "invoke-static/range {p0 .. p1}, $RUNTIME_CLASS->preview(Ljava/lang/Object;Ljava/lang/Object;)V")
                }
                enable("hasPreview")
            }
        }
    }
}
