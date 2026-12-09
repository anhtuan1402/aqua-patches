package app.aqua.patches.facebook

import app.aqua.patches.shared.Constants.COMPATIBILITY_FACEBOOK
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction

@Suppress("unused")
val facebookLiquidGlassNavBarPatch = patch(
    name = "Liquid Glass navigation bar",
    description = "Transforms Facebook's navigation tab bar into a floating translucent Liquid Glass crystal capsule with specular sheen. Supports live toggling in Aqua Settings.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_FACEBOOK)
    extendWith("extensions/extension.mpe")

    execute {
        registerFacebookSetting("liquidGlassNavRegistered")

        val tabOnLayout = FbTabBarOnLayoutFingerprint.method
        val glassCall = "$FB_LIQUID_GLASS->onTabBarLayout(Landroid/view/ViewGroup;)V"
        if (tabOnLayout.implementation!!.instructions.none {
                (it as? ReferenceInstruction)?.reference?.toString() == glassCall
            }
        ) {
            val retIndices = tabOnLayout.implementation!!.instructions.withIndex()
                .filter { it.value.opcode == Opcode.RETURN_VOID }
                .map { it.index }
            retIndices.asReversed().forEach { idx ->
                tabOnLayout.addInstructions(idx, "invoke-static {p0}, $glassCall")
            }
        }
    }
}
