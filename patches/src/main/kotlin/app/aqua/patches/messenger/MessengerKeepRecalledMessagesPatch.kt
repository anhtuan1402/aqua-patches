package app.aqua.patches.messenger

import app.aqua.patches.shared.Constants.COMPATIBILITY_MESSENGER
import app.morphe.patcher.Fingerprint
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.extensions.InstructionExtensions.replaceInstructions
import app.morphe.patcher.methodCall
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch
import app.morphe.patcher.string
import com.android.tools.smali.dexlib2.Opcode
import com.android.tools.smali.dexlib2.iface.instruction.OneRegisterInstruction
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.instruction.RegisterRangeInstruction
import com.android.tools.smali.dexlib2.iface.reference.FieldReference
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val CAPABILITIES_TYPE = "Lcom/facebook/xapp/messaging/capability/vector/Capabilities;"
private const val NOTIFICATION_TYPE =
    "Lcom/facebook/messenger/notification/engine/MSGOpenPathRenderedNotification;"
private const val NEW_MSG_NOTIFICATION_TYPE =
    "Lcom/facebook/messaging/notify/type/NewMessageNotification;"

/**
 * Resolves the obfuscated MSYS message-list interface (LX/7AO;), attachment-list interface
 * (LX/5pF;), message-builder base class (LX/6Cx;), tombstone builder (LX/AYm;), and field/method
 * names directly from Messenger's unknown-message diagnostics logger.
 */
private object MessageMetadataLoggerFingerprint : Fingerprint(
    filters = listOf(
        string("Got unknown message in prod build"),
        string("hasText"),
        string("hasSticker"),
        string("isPlaceholder"),
        string("isUnsent"),
    ),
)

/**
 * Notification-engine converter invoked for incoming messages even when the user is not viewing
 * the conversation, allowing us to cache messages before the sender unsends them.
 */
private object NotificationToMessageFingerprint : Fingerprint(
    parameters = listOf(NOTIFICATION_TYPE),
    returnType = NEW_MSG_NOTIFICATION_TYPE,
    filters = listOf(
        methodCall(
            definingClass = NOTIFICATION_TYPE,
            name = "getIsUnsent",
        ),
    ),
)

@Suppress("unused")
val messengerKeepRecalledMessagesPatch = patch(
    name = "Keep recalled messages",
    description = "Keep and restore unsent/recalled Messenger messages (including E2EE chats and messages recalled before opening the thread) with a recalled label when enabled in Aqua Settings.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_MESSENGER)

    extendWith("extensions/extension.mpe")

    execute {
        check(MessageMetadataLoggerFingerprint.matchAll(1..1).size == 1)
        val metaMethod = MessageMetadataLoggerFingerprint.method
        val metaParams = metaMethod.parameterTypes.map { it.toString() }
        check(metaParams.size == 8) { "Unexpected MessageMetadataLogger parameter count: ${metaParams.size}" }

        val attachListType = metaParams[0]
        val msgListType = metaParams[1]
        val msgBuilderBaseType = metaMethod.returnType

        val metaInsns = metaMethod.implementation!!.instructions.toList()

        fun findMsgListCallNear(anchor: String, returnType: String, backward: Boolean): String {
            val anchorIdx = metaInsns.indexOfFirst {
                ((it as? ReferenceInstruction)?.reference as? StringReference)?.string == anchor
            }
            check(anchorIdx >= 0) { "Anchor string '$anchor' not found in MessageMetadataLogger" }
            val range = if (backward) {
                (anchorIdx - 1 downTo maxOf(0, anchorIdx - 12))
            } else {
                (anchorIdx + 1..minOf(metaInsns.lastIndex, anchorIdx + 12))
            }
            for (i in range) {
                val ref = (metaInsns[i] as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (ref.definingClass == msgListType &&
                    ref.parameterTypes.size == 1 &&
                    ref.parameterTypes[0].toString() == "I" &&
                    ref.returnType == returnType
                ) {
                    return ref.name
                }
            }
            error("Could not resolve $msgListType method near '$anchor' returning $returnType")
        }

        fun findAttachCallNear(anchor: String, returnType: String): String {
            val anchorIdx = metaInsns.indexOfFirst {
                ((it as? ReferenceInstruction)?.reference as? StringReference)?.string == anchor
            }
            if (anchorIdx < 0) return ""
            for (i in (anchorIdx - 8).coerceAtLeast(0)..(anchorIdx + 8).coerceAtMost(metaInsns.lastIndex)) {
                val ref = (metaInsns[i] as? ReferenceInstruction)?.reference as? MethodReference ?: continue
                if (ref.definingClass == attachListType &&
                    ref.parameterTypes.size == 1 &&
                    ref.parameterTypes[0].toString() == "I" &&
                    ref.returnType == returnType
                ) {
                    return ref.name
                }
            }
            return ""
        }

        val textMethodName = findMsgListCallNear("hasText", "Ljava/lang/String;", backward = true)
        val stickerMethodName = findMsgListCallNear("hasSticker", "Ljava/lang/Long;", backward = true)
        val placeholderMethodName = findMsgListCallNear("isPlaceholder", "Z", backward = false)
        val unsentMethodName = findMsgListCallNear("isUnsent", "Z", backward = false)
        val attachTypeMethodName = findAttachCallNear("hasNonXmaAttachment", "I")
        val attachTitleMethodName = findAttachCallNear("xmaLayoutType", "Ljava/lang/String;")

        // Locate the single thread row-builder orchestrator (LX/4xm;.A00) that invokes LX/552;.A6e
        // and then populates sender/id/timestamp metadata via LX/4uN;.A00.
        val rowBuilderMatches = mutableListOf<Pair<String, com.android.tools.smali.dexlib2.iface.Method>>()
        classDefForEach { cls ->
            for (m in cls.methods) {
                val params = m.parameterTypes
                if (params.size == 8 &&
                    params[0].toString() == msgListType &&
                    params[1].toString() == CAPABILITIES_TYPE &&
                    params[6].toString() == "I" &&
                    params[7].toString() == "I" &&
                    m.implementation != null
                ) {
                    rowBuilderMatches.add(cls.type to m)
                }
            }
        }
        check(rowBuilderMatches.size == 1) {
            "Expected 1 thread row-builder method, found ${rowBuilderMatches.size}"
        }
        val (rowBuilderClassType, rowBuilderDef) = rowBuilderMatches.single()
        val rowBuilderParams = rowBuilderDef.parameterTypes.map { it.toString() }
        val rowBuilder = mutableClassDefBy(rowBuilderClassType).methods.single {
            it.name == rowBuilderDef.name &&
                it.parameterTypes.map { p -> p.toString() } == rowBuilderParams &&
                it.returnType == rowBuilderDef.returnType
        }

        val rowInsns = rowBuilder.implementation!!.instructions.toList()
        // Find: invoke-interface/range {v5..v13}, LX/552;.A6e:(attachList, msgList, ...) -> msgBuilderBaseType
        val builderCallIdx = rowInsns.indexOfFirst { insn ->
            val ref = (insn as? ReferenceInstruction)?.reference as? MethodReference ?: return@indexOfFirst false
            ref.returnType == msgBuilderBaseType &&
                ref.parameterTypes.size == 8 &&
                ref.parameterTypes[0].toString() == attachListType &&
                ref.parameterTypes[1].toString() == msgListType
        }
        check(builderCallIdx >= 0) { "Could not locate message-builder dispatch call in $rowBuilderClassType" }
        val builderCall = rowInsns[builderCallIdx] as RegisterRangeInstruction
        val attachReg = builderCall.startRegister + 1
        val msgListReg = builderCall.startRegister + 2
        val indexReg = builderCall.startRegister + 7

        val moveResultInsn = rowInsns[builderCallIdx + 1]
        check(moveResultInsn.opcode == Opcode.MOVE_RESULT_OBJECT)
        val resultReg = (moveResultInsn as OneRegisterInstruction).registerA

        val ifEqzInsn = rowInsns[builderCallIdx + 2]
        check(ifEqzInsn.opcode == Opcode.IF_EQZ)
        check(attachReg < 16 && msgListReg < 16 && indexReg < 16 && resultReg < 16) {
            "Registers out of 4-bit range: list=$msgListReg idx=$indexReg att=$attachReg res=$resultReg"
        }

        // Resolve msgIdMethod (CP2) by inspecting the metadata populator (LX/4uN;.A00) invoked right
        // after builder dispatch with (FbUserSession, msgListType, ..., msgBuilderBaseType, I, I)V.
        val metadataCallRef = rowInsns.drop(builderCallIdx + 3)
            .mapNotNull { (it as? ReferenceInstruction)?.reference as? MethodReference }
            .firstOrNull { ref ->
                ref.returnType == "V" &&
                    ref.parameterTypes.size == 8 &&
                    ref.parameterTypes[1].toString() == msgListType &&
                    ref.parameterTypes[5].toString() == msgBuilderBaseType
            }
        checkNotNull(metadataCallRef) { "Could not locate message metadata populator call" }

        val metadataParams = metadataCallRef.parameterTypes.map { it.toString() }
        val metadataMethod = mutableClassDefBy(metadataCallRef.definingClass).methods.single {
            it.name == metadataCallRef.name &&
                it.parameterTypes.map { p -> p.toString() } == metadataParams
        }
        val mdInsns = metadataMethod.implementation!!.instructions.toList()
        var msgIdMethodName = ""
        for (i in mdInsns.indices) {
            val ref = (mdInsns[i] as? ReferenceInstruction)?.reference as? MethodReference ?: continue
            if (ref.definingClass != msgListType ||
                ref.parameterTypes.size != 1 ||
                ref.parameterTypes[0].toString() != "I" ||
                ref.returnType != "Ljava/lang/String;"
            ) continue
            // Look ahead a few instructions for IPUT_OBJECT into msgBuilderBaseType (LX/6Cx;.A08).
            val storesToBuilder = (i + 1..minOf(mdInsns.lastIndex, i + 4)).any { j ->
                mdInsns[j].opcode == Opcode.IPUT_OBJECT &&
                    ((mdInsns[j] as ReferenceInstruction).reference as? FieldReference)?.let { f ->
                        f.definingClass == msgBuilderBaseType && f.type == "Ljava/lang/String;"
                    } == true
            }
            if (storesToBuilder) {
                msgIdMethodName = ref.name
                break
            }
        }
        check(msgIdMethodName.isNotEmpty()) { "Could not resolve msgId getter on $msgListType" }

        // Resolve the standard text-message builder subclass (LX/AQg; — unique subclass of LX/6Cx;
        // with a 0-arg constructor and exactly one CharSequence field) and tombstone builder (LX/AYm;).
        var textBuilderType = ""
        var textBuilderField = ""
        var tombstoneBuilderType = ""
        var tombstoneTextField = ""
        classDefForEach { cls ->
            if (cls.superclass != msgBuilderBaseType) return@classDefForEach
            val hasZeroArgCtor = cls.directMethods.any {
                it.name == "<init>" && it.parameterTypes.isEmpty()
            }
            if (!hasZeroArgCtor) return@classDefForEach

            val charSeqFields = cls.instanceFields.filter { it.type == "Ljava/lang/CharSequence;" }
            if (charSeqFields.size == 1 && cls.instanceFields.none { it.type == "Ljava/lang/String;" }) {
                textBuilderType = cls.type
                textBuilderField = charSeqFields.single().name
            }

            val strFields = cls.instanceFields.filter { it.type == "Ljava/lang/String;" }
            val boolFields = cls.instanceFields.filter { it.type == "Z" }
            if (strFields.size == 1 && boolFields.size == 2 && cls.instanceFields.count() == 3) {
                tombstoneBuilderType = cls.type
                tombstoneTextField = strFields.single().name
            }
        }
        check(textBuilderType.isNotEmpty() && textBuilderField.isNotEmpty()) {
            "Could not resolve text message builder subclass of $msgBuilderBaseType"
        }

        // Convert smali descriptor "LX/AQg;" -> dotted JVM class name "X.AQg".
        fun toJvmName(desc: String): String =
            if (desc.startsWith("L") && desc.endsWith(";")) {
                desc.substring(1, desc.length - 1).replace('/', '.')
            } else {
                desc
            }

        // Bake resolved obfuscated names into MessengerRecalledMessages.
        val extClass = mutableClassDefBy(MESSENGER_RECALLED_MESSAGES)
        fun bake(methodName: String, value: String) {
            val escaped = value.replace("\\", "\\\\").replace("\"", "\\\"")
            extClass.methods.single { it.name == methodName }.replaceInstructions(
                0,
                """
                    const-string v0, "$escaped"
                    return-object v0
                """.trimIndent(),
            )
        }
        bake("msgIdMethodName", msgIdMethodName)
        bake("textMethodName", textMethodName)
        bake("unsentMethodName", unsentMethodName)
        bake("placeholderMethodName", placeholderMethodName)
        bake("stickerMethodName", stickerMethodName)
        bake("attachTypeMethodName", attachTypeMethodName)
        bake("attachTitleMethodName", attachTitleMethodName)
        bake("textBuilderClassName", toJvmName(textBuilderType))
        bake("textBuilderFieldName", textBuilderField)
        bake("tombstoneBuilderClassName", toJvmName(tombstoneBuilderType))
        bake("tombstoneTextFieldName", tombstoneTextField)

        // Hook 1: Insert row cache + recall restoration immediately after non-null builder is returned.
        rowBuilder.addInstructions(
            builderCallIdx + 3,
            """
                invoke-static {v$msgListReg, v$indexReg, v$attachReg, v$resultReg}, $MESSENGER_RECALLED_MESSAGES->processRow(Ljava/lang/Object;ILjava/lang/Object;Ljava/lang/Object;)Ljava/lang/Object;
                move-result-object v$resultReg
                check-cast v$resultReg, $msgBuilderBaseType
            """.trimIndent(),
        )

        // Hook 2: Cache incoming push notifications so messages unsent before opening the chat
        // are still restored. Use invoke-static/range because p1 can exceed register 15.
        NotificationToMessageFingerprint.matchOrNull()?.method?.addInstructions(
            0,
            "invoke-static/range {p1 .. p1}, $MESSENGER_RECALLED_MESSAGES->onNotification(Ljava/lang/Object;)V",
        )

        attachMessengerSettings("attachRecalledMessages")
    }
}
