package app.aqua.patches.messenger

import app.aqua.patches.shared.Constants.COMPATIBILITY_MESSENGER
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.fieldAccess
import app.morphe.patcher.literal
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import app.morphe.patcher.util.proxy.mutableTypes.MutableMethod
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.WideLiteralInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference

// MobileConfig boolean flags gating InboxThreadPreviewDialogFragment on long press & prewarm.
private const val MC_INBOX_PREVIEW_ENABLED = 72344781321159966L // 0x10105320000451e
private const val MC_INBOX_PREVIEW_E2EE = 72344966004754421L    // 0x101055d000047f5

private const val INBOX_PREVIEW_DIALOG_CLASS =
    "Lcom/facebook/messaging/threadlist/threaditemmenu/preview/InboxThreadPreviewDialogFragment;"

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

// Static eligibility check returning null when preview is allowed, or a disallow reason enum
// (e.g. MESSAGE_REQUEST_OR_SPAM, RESTRICTED, DISAPPEARING_MESSAGES, AI_THREAD).
private object PreviewEligibilityCheckFingerprint : Fingerprint(
    returnType = "L",
    parameters = listOf("Lcom/facebook/messaging/model/threads/ThreadSummary;", "L"),
    filters = listOf(
        fieldAccess(
            definingClass = "Lcom/facebook/xapp/messaging/msys/threadsummary/metadata/thread/MsysThreadTypeMetadata;",
            opcode = Opcode.SGET_OBJECT,
        ),
        literal(306),
        methodCall(
            definingClass = "Lcom/facebook/xapp/messaging/capability/vector/Capabilities;",
            parameters = listOf("I"),
            returnType = "Z",
        ),
        literal(314),
    ),
    custom = { method, _ ->
        (method.accessFlags and AccessFlags.STATIC.value) != 0
    },
)

private object InboxPreviewCreateViewFingerprint : Fingerprint(
    definingClass = INBOX_PREVIEW_DIALOG_CLASS,
    name = "onCreateView",
    returnType = "Landroid/view/View;",
    parameters = listOf(
        "Landroid/view/LayoutInflater;",
        "Landroid/view/ViewGroup;",
        "Landroid/os/Bundle;",
    ),
)

private object InboxPreviewRevealFingerprint : Fingerprint(
    definingClass = INBOX_PREVIEW_DIALOG_CLASS,
    returnType = "V",
    parameters = listOf("Z"),
    filters = listOf(
        methodCall(
            definingClass = "Landroid/view/View;",
            name = "animate",
        ),
        methodCall(
            definingClass = "Landroid/view/ViewPropertyAnimator;",
            name = "setDuration",
            parameters = listOf("J"),
        ),
    ),
)

private object InboxPreviewOnDismissFingerprint : Fingerprint(
    definingClass = INBOX_PREVIEW_DIALOG_CLASS,
    name = "onDismiss",
    returnType = "V",
    parameters = listOf("Landroid/content/DialogInterface;"),
)

private object InboxPreviewOnDestroyViewFingerprint : Fingerprint(
    definingClass = INBOX_PREVIEW_DIALOG_CLASS,
    name = "onDestroyView",
    returnType = "V",
    parameters = emptyList(),
)

private object InboxPreviewBuildMenuFingerprint : Fingerprint(
    definingClass = INBOX_PREVIEW_DIALOG_CLASS,
    returnType = "V",
    parameters = listOf(INBOX_PREVIEW_DIALOG_CLASS, "L"),
    filters = listOf(
        methodCall(
            definingClass = "Ljava/util/List;",
            name = "isEmpty",
            returnType = "Z",
        ),
        methodCall(
            definingClass = "Ljava/util/List;",
            name = "iterator",
            returnType = "Ljava/util/Iterator;",
        ),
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

private fun hookEligibilityCheck(method: MutableMethod) {
    val returnType = method.returnType
    val insns = method.implementation!!.instructions.toList()
    val returnIndices = insns.indices.filter { insns[it].opcode == Opcode.RETURN_OBJECT }
    check(returnIndices.isNotEmpty()) { "No return-object instructions in $method" }

    returnIndices.asReversed().forEach { idx ->
        val reg = (insns[idx] as OneRegisterInstruction).registerA
        val invoke = if (reg < 16) {
            "invoke-static {v$reg}, $MESSENGER_CHAT_PREVIEW->overrideDisallowedReason(Ljava/lang/Object;)Ljava/lang/Object;"
        } else {
            "invoke-static/range {v$reg .. v$reg}, $MESSENGER_CHAT_PREVIEW->overrideDisallowedReason(Ljava/lang/Object;)Ljava/lang/Object;"
        }
        method.addInstructions(
            idx,
            """
                $invoke
                move-result-object v$reg
                check-cast v$reg, $returnType
            """.trimIndent(),
        )
    }
}

private fun hookPreviewCreateView(method: MutableMethod) {
    val insns = method.implementation!!.instructions.toList()
    val thisReg = method.implementation!!.registerCount - 4
    val returnIndices = insns.indices.filter { insns[it].opcode == Opcode.RETURN_OBJECT }
    check(returnIndices.isNotEmpty()) { "No return-object in InboxThreadPreviewDialogFragment.onCreateView" }

    returnIndices.asReversed().forEach { idx ->
        val retReg = (insns[idx] as OneRegisterInstruction).registerA
        check(thisReg < 16 && retReg < 16) {
            "Register index >= 16 in InboxThreadPreviewDialogFragment.onCreateView (this=$thisReg, ret=$retReg)"
        }
        method.addInstructions(
            idx,
            "invoke-static {p0, v$retReg}, $MESSENGER_CHAT_PREVIEW->onPreviewViewCreated(Ljava/lang/Object;Landroid/view/View;)V",
        )
    }
}

private fun hookPreviewReveal(method: MutableMethod) {
    val insns = method.implementation!!.instructions.toList()
    val revealReturns = linkedSetOf<Int>()

    // Animated reveal path: first return-void after the last ViewPropertyAnimator.setDuration(J).
    val lastSetDuration = insns.indexOfLast { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        ref?.definingClass == "Landroid/view/ViewPropertyAnimator;" && ref.name == "setDuration"
    }
    if (lastSetDuration >= 0) {
        val retIdx = (lastSetDuration + 1 until insns.size).firstOrNull { insns[it].opcode == Opcode.RETURN_VOID }
        if (retIdx != null) revealReturns += retIdx
    }

    // Instant reveal path: first return-void after View.setScaleY(F).
    val lastSetScaleY = insns.indexOfLast { insn ->
        val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
        ref?.definingClass == "Landroid/view/View;" && ref.name == "setScaleY"
    }
    if (lastSetScaleY >= 0) {
        val retIdx = (lastSetScaleY + 1 until insns.size).firstOrNull { insns[it].opcode == Opcode.RETURN_VOID }
        if (retIdx != null) revealReturns += retIdx
    }

    check(revealReturns.isNotEmpty()) { "Could not locate reveal return-void sites in $method" }

    revealReturns.sortedDescending().forEach { idx ->
        method.addInstructions(
            idx,
            "invoke-static {p0}, $MESSENGER_CHAT_PREVIEW->onPreviewReveal(Ljava/lang/Object;)V",
        )
    }
}

@Suppress("unused")
val messengerPreviewChatOnLongPressPatch = patch(
    name = "Preview chat on long press",
    description = "Unlocks Messenger's long-press chat preview in Inbox, E2EE, and Message Requests with iPhone-style Peek & Pop blur, haptics, and spring animations.",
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

        // Allow Message Requests ("tin nhắn chờ"), Spam, Restricted, Disappearing, and AI threads.
        check(PreviewEligibilityCheckFingerprint.matchAll(1..1).size == 1)
        hookEligibilityCheck(PreviewEligibilityCheckFingerprint.method)

        // Upgrade InboxThreadPreviewDialogFragment to iPhone-style Peek & Pop aesthetics & motion.
        check(InboxPreviewCreateViewFingerprint.matchAll(1..1).size == 1)
        hookPreviewCreateView(InboxPreviewCreateViewFingerprint.method)

        check(InboxPreviewRevealFingerprint.matchAll(1..1).size == 1)
        hookPreviewReveal(InboxPreviewRevealFingerprint.method)

        check(InboxPreviewOnDismissFingerprint.matchAll(1..1).size == 1)
        InboxPreviewOnDismissFingerprint.method.addInstructions(
            0,
            "invoke-static {p0}, $MESSENGER_CHAT_PREVIEW->onPreviewDismissed(Ljava/lang/Object;)V",
        )

        check(InboxPreviewOnDestroyViewFingerprint.matchAll(1..1).size == 1)
        InboxPreviewOnDestroyViewFingerprint.method.addInstructions(
            0,
            "invoke-static {p0}, $MESSENGER_CHAT_PREVIEW->onPreviewDismissed(Ljava/lang/Object;)V",
        )

        // Trim the native long-press action menu to a compact iPhone-style set of core actions.
        InboxPreviewBuildMenuFingerprint.matchOrNull()?.let { menuMatch ->
            val buildMenu = menuMatch.method
            val insns = buildMenu.implementation!!.instructions.toList()
            val iterIdx = insns.indexOfFirst { insn ->
                val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference
                ref?.definingClass == "Ljava/util/List;" && ref.name == "iterator"
            }
            if (iterIdx > 0) {
                val listReadIdx = (iterIdx - 1 downTo 0).firstOrNull { idx ->
                    insns[idx].opcode == Opcode.IGET_OBJECT &&
                        ((insns[idx] as ReferenceInstruction).reference as FieldReference).let { f ->
                            f.definingClass == INBOX_PREVIEW_DIALOG_CLASS && f.type == "Ljava/util/List;"
                        }
                }
                if (listReadIdx != null) {
                    val reg = (insns[listReadIdx] as TwoRegisterInstruction).registerA
                    val invoke = if (reg < 16) {
                        "invoke-static {v$reg}, $MESSENGER_CHAT_PREVIEW->trimActionMenuItems(Ljava/util/List;)Ljava/util/List;"
                    } else {
                        "invoke-static/range {v$reg .. v$reg}, $MESSENGER_CHAT_PREVIEW->trimActionMenuItems(Ljava/util/List;)Ljava/util/List;"
                    }
                    buildMenu.addInstructions(
                        listReadIdx + 1,
                        """
                            $invoke
                            move-result-object v$reg
                        """.trimIndent(),
                    )
                }
            }
        }
    }
}
