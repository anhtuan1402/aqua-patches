package app.aquamorphe.patches.messenger

import app.aquamorphe.patches.shared.Constants.COMPATIBILITY_MESSENGER
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.literal
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction

// MobileConfig boolean flags gating InboxThreadPreviewDialogFragment on long press & prewarm.
private const val MC_INBOX_PREVIEW_ENABLED = 72344781321159966L // 0x10105320000451e
private const val MC_INBOX_PREVIEW_E2EE = 72344966004754421L    // 0x101055d000047f5

private object DefaultThreadListClickHandlerPreviewFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf("I", "Ljava/lang/Object;"),
    filters = listOf(
        literal(MC_INBOX_PREVIEW_ENABLED),
        string("InboxThreadPreviewDialogFragment"),
        string("InboxThreadPreviewDialogFragment.arg_is_prewarm"),
    ),
)

private object ThreadListPreviewPrewarmFingerprint : Fingerprint(
    returnType = "Ljava/lang/Object;",
    parameters = listOf("I", "Ljava/lang/Object;", "Ljava/lang/Object;"),
    filters = listOf(
        literal(MC_INBOX_PREVIEW_ENABLED),
        string("InboxThreadPreviewDialogFragment"),
    ),
)

private fun hookPreviewGates(method: MutableMethod) {
    val insns = method.implementation!!.instructions.toList()
    val insertTargets = mutableListOf<Pair<Int, Int>>() // (insertIdx, resultReg)

    for (i in insns.indices) {
        val wide = insns[i] as? WideLiteralInstruction ?: continue
        if (wide.wideLiteral != MC_INBOX_PREVIEW_ENABLED && wide.wideLiteral != MC_INBOX_PREVIEW_E2EE) {
            continue
        }
        // Look ahead up to 3 instructions for move-result after the MobileConfig boolean lookup.
        for (j in (i + 1)..minOf(i + 3, insns.lastIndex)) {
            if (insns[j].opcode == Opcode.MOVE_RESULT) {
                val resReg = (insns[j] as OneRegisterInstruction).registerA
                insertTargets += (j + 1) to resReg
                break
            }
        }
    }

    check(insertTargets.isNotEmpty()) { "No preview MobileConfig gate move-result found in $method" }

    insertTargets.asReversed().forEach { (insertIdx, reg) ->
        val smali = if (reg < 16) {
            """
                invoke-static {v$reg}, $MESSENGER_CHAT_PREVIEW->overridePreviewGate(Z)Z
                move-result v$reg
            """.trimIndent()
        } else {
            """
                invoke-static/range {v$reg .. v$reg}, $MESSENGER_CHAT_PREVIEW->overridePreviewGate(Z)Z
                move-result v$reg
            """.trimIndent()
        }
        method.addInstructions(insertIdx, smali)
    }
}

@Suppress("unused")
val messengerPreviewChatOnLongPressPatch = patch(
    name = "Preview chat on long press",
    description = "Unlocks Messenger's long-press chat preview dialog in the Inbox (including end-to-end encrypted conversations).",
    default = true,
) {
    compatibleWith(COMPATIBILITY_MESSENGER)
    extendWith("extensions/extension.mpe")

    execute {
        attachMessengerSettings("attachPreviewChat")

        check(DefaultThreadListClickHandlerPreviewFingerprint.matchAll(1..1).size == 1)
        hookPreviewGates(DefaultThreadListClickHandlerPreviewFingerprint.method)

        check(ThreadListPreviewPrewarmFingerprint.matchAll(1..1).size == 1)
        hookPreviewGates(ThreadListPreviewPrewarmFingerprint.method)
    }
}
