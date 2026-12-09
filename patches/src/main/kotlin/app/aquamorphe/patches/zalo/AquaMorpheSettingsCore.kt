package app.aquamorphe.patches.zalo

import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.getInstruction
import app.morphe.patcher.fieldAccess
import app.morphe.patcher.methodCall
import com.android.tools.smali.dexlib2.AccessFlags
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.FiveRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference

internal object ZaloSettingsFingerprint : Fingerprint(
    definingClass = "Lcom/zing/zalo/ui/settings/SettingV2View;",
    returnType = "Landroid/view/View;",
    accessFlags = listOf(AccessFlags.PUBLIC, AccessFlags.FINAL),
    parameters = listOf("Landroid/view/LayoutInflater;", "Landroid/widget/LinearLayout;", "Landroid/os/Bundle;"),
    filters = listOf(
        fieldAccess(opcode = Opcode.SGET, name = "setting_v2_view", type = "I"),
        methodCall(definingClass = "Landroid/view/LayoutInflater;", name = "inflate"),
        fieldAccess(opcode = Opcode.SGET, name = "itemPrivacy", type = "I"),
    ),
)

/** Adds the AquaMorphe Settings entry for the feature behind [methodName] to Zalo's settings screen. */
internal fun attachAquaMorpheSettings(methodName: String) {
    check(ZaloSettingsFingerprint.matchAll(1..1).size == 1)
    val settings = ZaloSettingsFingerprint.method
    if (settings.implementation!!.instructions.any {
            (it as? ReferenceInstruction)?.reference?.toString() ==
                "$AQUAMORPHE_SETTINGS->$methodName(Landroid/view/View;Landroid/view/View;)V"
        }
    ) return
    val privacyIndex = settings.implementation!!.instructions.indexOfFirst {
        it.opcode == Opcode.SGET &&
            ((it as? ReferenceInstruction)?.reference as? FieldReference)?.name == "itemPrivacy"
    }
    check(privacyIndex >= 0)
    val lookup = settings.getInstruction<FiveRegisterInstruction>(privacyIndex + 1)
    check(lookup.opcode == Opcode.INVOKE_STATIC && lookup.registerCount == 2)
    val privacy = settings.getInstruction<OneRegisterInstruction>(privacyIndex + 2)
    check(privacy.opcode == Opcode.MOVE_RESULT_OBJECT)
    check(settings.getInstruction<OneRegisterInstruction>(privacyIndex + 3).opcode == Opcode.CHECK_CAST)
    check(settings.getInstruction<OneRegisterInstruction>(privacyIndex + 4).opcode == Opcode.IF_EQZ)
    check(settings.getInstruction<OneRegisterInstruction>(privacyIndex + 4).registerA == privacy.registerA)
    settings.addInstructions(
        privacyIndex + 5,
        "invoke-static {v${lookup.registerC}, v${privacy.registerA}}, " +
            "$AQUAMORPHE_SETTINGS->$methodName(Landroid/view/View;Landroid/view/View;)V",
    )
}
