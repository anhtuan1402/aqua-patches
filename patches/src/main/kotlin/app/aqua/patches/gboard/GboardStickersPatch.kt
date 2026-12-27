package app.aqua.patches.gboard

import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.document
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.patch

internal val gboardAquaExtensionPatch = patch(description = "Shared Aqua runtime for Gboard.") {
    extendWith("extensions/coloros17-gboard.mpe")
}

@Suppress("unused")
val gboardPersonalStickersPatch = patch(
    name = "Aqua Personal Stickers",
    description = "Save images in a private sticker tray. Tap the movable smiley to insert a PNG in supported chats or manage your collection.",
    default = false,
) {
    compatibleWith(Constants.COMPATIBILITY_GBOARD)
    dependsOn(gboardAquaExtensionPatch)
    execute {
        var service = mutableClassDefBy("Lcom/android/inputmethod/latin/LatinIME;")
        while (service.superclass != "Landroid/inputmethodservice/InputMethodService;") {
            service = mutableClassDefBy(requireNotNull(service.superclass))
        }
        fun hook(name: String, signature: String, callback: String) {
            val method = service.methods.single {
                it.name == name && it.parameterTypes.joinToString("") == signature && it.returnType == "V"
            }
            method.addInstructions(
                0,
                "invoke-static/range {p0 .. p0}, Ldev/coloros17/gboard/extension/stickers/StickerPanel;->" +
                    "${callback}(Landroid/inputmethodservice/InputMethodService;)V",
            )
        }
        hook("onStartInputView", "Landroid/view/inputmethod/EditorInfo;Z", "attach")
        hook("onFinishInputView", "Z", "detach")
        hook("onDestroy", "", "detach")
    }

    // Use the final package name even when the user also selects Package Rename.
    finalize {
        document("AndroidManifest.xml").use { doc ->
            val app = doc.getElementsByTagName("application").item(0)
            val ns = "http://schemas.android.com/apk/res/android"
            fun register(tag: String, name: String) = doc.createElement(tag).apply {
                setAttributeNS(ns, "android:name", "dev.coloros17.gboard.extension.stickers.$name")
                setAttributeNS(ns, "android:exported", "false")
                app.appendChild(this)
            }
            register("activity", "StickerActivity").apply {
                setAttributeNS(ns, "android:theme", "@android:style/Theme.DeviceDefault.NoActionBar")
                setAttributeNS(ns, "android:excludeFromRecents", "true")
                setAttributeNS(ns, "android:taskAffinity", "")
            }
            register("provider", "StickerProvider").apply {
                val pkg = doc.documentElement.getAttribute("package")
                setAttributeNS(ns, "android:authorities", "$pkg.aqua.stickers")
                setAttributeNS(ns, "android:grantUriPermissions", "true")
            }
        }
    }
}
