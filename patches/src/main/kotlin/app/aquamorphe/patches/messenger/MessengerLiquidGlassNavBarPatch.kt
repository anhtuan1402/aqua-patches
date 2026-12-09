package app.aquamorphe.patches.messenger

import app.aquamorphe.patches.shared.Constants.COMPATIBILITY_MESSENGER
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.TwoRegisterInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

// 1. M4TabNavigationFragment.onViewCreated(View, Bundle) — watches bottom navigation bar root.
private object M4TabNavOnViewCreatedFingerprint : Fingerprint(
    name = "onViewCreated",
    returnType = "V",
    parameters = listOf("Landroid/view/View;", "Landroid/os/Bundle;"),
    filters = listOf(
        string("M4TabNavigationFragment.onViewCreated"),
    ),
)

// 2. Floating tab bar ViewGroup (LX/4PP).onAttachedToWindow()V — attaches directly to the tab bar.
private object FloatingTabBarOnAttachedFingerprint : Fingerprint(
    name = "onAttachedToWindow",
    returnType = "V",
    parameters = listOf(),
    custom = { _, classDef ->
        classDef.superclass == "Landroid/view/ViewGroup;" &&
            classDef.methods.any { m ->
                m.name == "shouldDelayChildPressedState" && m.returnType == "Z"
            } &&
            classDef.methods.any { m ->
                m.parameterTypes.firstOrNull() == "Lcom/facebook/litho/ComponentTree;"
            }
    },
)

// 3. InboxThreadPreviewDialogFragment.onCreateView — applies matching Liquid Glass rim to preview card.
private object PreviewCardOnCreateViewFingerprint : Fingerprint(
    definingClass = "Lcom/facebook/messaging/threadlist/threaditemmenu/preview/InboxThreadPreviewDialogFragment;",
    name = "onCreateView",
    returnType = "Landroid/view/View;",
    parameters = listOf(
        "Landroid/view/LayoutInflater;",
        "Landroid/view/ViewGroup;",
        "Landroid/os/Bundle;",
    ),
    filters = listOf(
        methodCall(
            definingClass = "Landroid/view/View;",
            name = "setClipToOutline",
            parameters = listOf("Z"),
        ),
    ),
)

@Suppress("unused")
val messengerLiquidGlassNavBarPatch = patch(
    name = "Liquid Glass navigation bar",
    description = "Transforms Messenger's bottom navigation bar into a floating translucent Liquid Glass capsule with live backdrop blur and adds a matching specular rim to the chat preview card. Supports live toggling in Settings.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_MESSENGER)
    extendWith("extensions/extension.mpe")

    execute {
        attachMessengerSettings("attachLiquidGlass")

        // 1. Hook M4TabNavigationFragment.onViewCreated(this p0, View p1, Bundle p2)
        check(M4TabNavOnViewCreatedFingerprint.matchAll(1..1).size == 1)
        val navOnViewCreated = M4TabNavOnViewCreatedFingerprint.method
        val superIdx = navOnViewCreated.implementation!!.instructions.indexOfFirst {
            it.opcode == Opcode.INVOKE_SUPER
        }
        check(superIdx >= 0) { "No invoke-super in M4TabNavigationFragment.onViewCreated" }
        navOnViewCreated.addInstructions(
            superIdx + 1,
            """
                move-object/from16 v0, p1
                invoke-static {v0}, $MESSENGER_LIQUID_GLASS->attachToNavRoot(Landroid/view/View;)V
            """.trimIndent(),
        )

        // 2. Hook floating tab bar ViewGroup.onAttachedToWindow()V
        val floatingMatches = FloatingTabBarOnAttachedFingerprint.matchAll(1..2)
        floatingMatches.forEach { match ->
            val onAttached = match.method
            val attachSuper = onAttached.implementation!!.instructions.indexOfFirst {
                it.opcode == Opcode.INVOKE_SUPER
            }
            if (attachSuper >= 0) {
                onAttached.addInstructions(
                    attachSuper + 1,
                    """
                        move-object/from16 v0, p0
                        invoke-static {v0}, $MESSENGER_LIQUID_GLASS->attachTabBar(Landroid/view/View;)V
                    """.trimIndent(),
                )
            }
        }

        // 3. Hook InboxThreadPreviewDialogFragment.onCreateView right after storing the preview FrameLayout.
        check(PreviewCardOnCreateViewFingerprint.matchAll(1..1).size == 1)
        val previewCreateView = PreviewCardOnCreateViewFingerprint.method
        val insns = previewCreateView.implementation!!.instructions.toList()
        val storeIdx = insns.indexOfFirst { insn ->
            insn.opcode == Opcode.IPUT_OBJECT &&
                ((insn as? ReferenceInstruction)?.reference as? FieldReference)?.type ==
                "Landroid/widget/FrameLayout;"
        }
        if (storeIdx >= 0) {
            val frameReg = (insns[storeIdx] as TwoRegisterInstruction).registerA
            val call = if (frameReg < 16) {
                "invoke-static {v$frameReg}, $MESSENGER_LIQUID_GLASS->stylePreviewCard(Landroid/view/View;)V"
            } else {
                "invoke-static/range {v$frameReg .. v$frameReg}, $MESSENGER_LIQUID_GLASS->stylePreviewCard(Landroid/view/View;)V"
            }
            previewCreateView.addInstructions(storeIdx + 1, call)
        }
    }
}
