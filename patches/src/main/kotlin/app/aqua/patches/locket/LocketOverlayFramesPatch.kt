package app.aqua.patches.locket

import app.aqua.patches.shared.Constants.COMPATIBILITY_LOCKET
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.patch
import app.morphe.patcher.patch.resourceFile

private val OVERLAY_FRAME_FILES = listOf(
    // Locket.vn & Viral Cute 1-Slot Frames
    "locket_gold_1.webp",
    "locket_news.webp",
    "dom_dom.webp",
    "hello_kitty_1.webp",
    "sweet_cute_1.webp",
    "seal_cute.webp",
    "polaroid_lidi.webp",
    "loopy_1.webp",
    "my_melody_1.webp",
    "cinnamoroll_1.webp",
    // iOS & Viral Trend Frames
    "ios_camera.webp",
    "macos_y2k.webp",
    "fuji_cam_ui.webp",
    "staff_id.webp",
    "love_receipt.webp",
    "cd_player.webp",
    "ig_post.webp",
    "doodle_cute.webp",
    "haru_film.webp",
    "love_letter.webp",
    "vhs_tape.webp",
    "ghibli_sky.webp",
    // Idol & Photoism
    "idol_heart.webp",
    "idol_peace.webp",
    "idol_photocard.webp",
    "idol_concert.webp",
    "idol_fansign.webp",
    "couple_polaroid.webp",
    // Mascots & Cute
    "capybara_chill.webp",
    "bunny_kuromi.webp",
    "cloud_puppy.webp",
    "cat_plushie.webp",
    // Aesthetic & Magazine
    "vogue_mag.webp",
    "camcorder_rec.webp",
    "coquette_bow.webp",
    "y2k_wings.webp",
    "manga_panel.webp",
    "cherry_picnic.webp",
    "matcha_cafe.webp",
    "sparkle_gold.webp",
)

@Suppress("unused")
val locketOverlayFramesPatch = patch(
    name = "Live WebP frames & Photobooth",
    description = "Adds live WebP camera frames (40 curated + 323 Elingo frames across 9 themes), 5 animated themes, offline beauty/makeup, and exact-cell Photobooth mode.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_LOCKET)
    dependsOn(locketSettingsCorePatch)
    extendWith("extensions/extension.mpe")

    execute {
        registerLocketSetting("cameraPatchRegistered")
        registerLocketSetting("photoboothPatchRegistered")

        val classLoader = LocketOverlayFramesAnchor::class.java.classLoader
        for (fileName in OVERLAY_FRAME_FILES) {
            val stream = classLoader?.getResourceAsStream("locket/frames/$fileName")
                ?: throw PatchException("Missing bundled WebP frame resource: locket/frames/$fileName")
            val dest = resourceFile("assets/aqua_frames/$fileName", copy = false)
            dest.parentFile?.mkdirs()
            stream.use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }

        // Bundle the 323 Elingo WebP frames + frames.json index for 100% offline use
        val elingoIndexBytes = classLoader?.getResourceAsStream("locket/elingo/frames.json")?.use { it.readBytes() }
            ?: throw PatchException("Missing bundled Elingo index: locket/elingo/frames.json")
        val indexDest = resourceFile("assets/aqua_elingo/frames.json", copy = false)
        indexDest.parentFile?.mkdirs()
        indexDest.writeBytes(elingoIndexBytes)

        val indexText = String(elingoIndexBytes, Charsets.UTF_8)
        val fileRegex = Regex("\"file\"\\s*:\\s*\"([^\"]+)\"")
        val elingoFiles = fileRegex.findAll(indexText).map { it.groupValues[1] }.distinct().toList()
        if (elingoFiles.isEmpty()) {
            throw PatchException("Elingo frames.json contains no frame entries")
        }
        for (fileName in elingoFiles) {
            val stream = classLoader.getResourceAsStream("locket/elingo/$fileName")
                ?: throw PatchException("Missing bundled Elingo WebP frame: locket/elingo/$fileName")
            val dest = resourceFile("assets/aqua_elingo/$fileName", copy = false)
            dest.parentFile?.mkdirs()
            stream.use { input ->
                dest.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
        }
    }
}

private object LocketOverlayFramesAnchor
