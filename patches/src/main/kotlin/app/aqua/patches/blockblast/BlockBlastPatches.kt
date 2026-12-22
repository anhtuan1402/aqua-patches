package app.aqua.patches.blockblast

import app.aqua.patches.shared.Constants.COMPATIBILITY_BLOCK_BLAST
import app.morphe.patcher.extensions.InstructionExtensions.addInstructions
import app.morphe.patcher.patch.PatchException
import app.morphe.patcher.patch.classDefForEach
import app.morphe.patcher.patch.mutableClassDefBy
import app.morphe.patcher.patch.mutableClassDefByOrNull
import app.morphe.patcher.patch.patch
import com.android.tools.smali.dexlib2.iface.Method
import com.android.tools.smali.dexlib2.iface.instruction.ReferenceInstruction
import com.android.tools.smali.dexlib2.iface.reference.MethodReference
import com.android.tools.smali.dexlib2.iface.reference.StringReference

private const val SP_STORE = "Lorg/cocos2dx/javascript/pay/SPStore;"
private const val SP_STORE_SINGLETON = "$SP_STORE->k()$SP_STORE"
private const val NOTIFY_SUB_STATE = "Lorg/cocos2dx/javascript/JsCallJava;->notifySubStateUpdate()V"

private fun Method.stringLiterals(): Set<String> {
    val insns = implementation?.instructions ?: return emptySet()
    val out = HashSet<String>()
    for (ins in insns) {
        val ref = (ins as? ReferenceInstruction)?.reference as? StringReference ?: continue
        out += ref.string
    }
    return out
}

private fun Method.calledMethodRefs(): List<MethodReference> {
    val insns = implementation?.instructions ?: return emptyList()
    return insns.mapNotNull { (it as? ReferenceInstruction)?.reference as? MethodReference }
}

private fun Method.findSpStoreBoolSetter(): MethodReference? =
    calledMethodRefs().firstOrNull {
        it.definingClass == SP_STORE &&
            it.returnType == "V" &&
            it.parameterTypes.map(CharSequence::toString) == listOf("Z")
    }

/**
 * Unlocks permanent VIP (ad-free subscription) status in Block Blast!.
 *
 * Adapted from rushiforai/morphe-patches with dynamic bytecode fingerprinting so it works on
 * both 10.4.5 (`wf.*`, `SPStore.N(Z)`) and 11.2.2 (`rg.*`, `SPStore.L(Z)`).
 */
@Suppress("unused")
val blockBlastUnlockVipPatch = patch(
    name = "Unlock VIP",
    description = "Grants permanent VIP (ad-free subscription) status in Block Blast!.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_BLOCK_BLAST)

    execute {
        var serverParserTarget: Pair<String, Method>? = null
        var notifyHubTarget: Pair<String, Method>? = null
        var purchaseHandlerTarget: Pair<String, Method>? = null
        var setVipMethodRef: MethodReference? = null

        classDefForEach { classDef ->
            for (method in classDef.methods) {
                if (method.implementation == null) continue
                val calls = method.calledMethodRefs()
                if (calls.none { it.toString() == SP_STORE_SINGLETON }) continue

                val params = method.parameterTypes.map(CharSequence::toString)
                val strings = method.stringLiterals()

                if (method.returnType == "I" &&
                    "expire_in_seconds" in strings &&
                    "expire_time" in strings &&
                    "sign_status" in strings
                ) {
                    val setter = method.findSpStoreBoolSetter()
                    if (setter != null) {
                        serverParserTarget = classDef.type to method
                        setVipMethodRef = setter
                    }
                } else if (method.returnType == "V" &&
                    params == listOf("Ljava/lang/String;") &&
                    calls.any { it.toString() == NOTIFY_SUB_STATE }
                ) {
                    notifyHubTarget = classDef.type to method
                } else if (method.returnType == "V" &&
                    "expire_in_seconds" in strings &&
                    "expire_time" in strings &&
                    "sign_status" in strings
                ) {
                    val setter = method.findSpStoreBoolSetter()
                    if (setter != null) {
                        purchaseHandlerTarget = classDef.type to method
                        if (setVipMethodRef == null) setVipMethodRef = setter
                    }
                }
            }
        }

        val setVipSig = setVipMethodRef?.toString()
            ?: throw PatchException("Block Blast Unlock VIP: could not find SPStore boolean VIP setter")

        val setVipAndNotify = """
            invoke-static {}, $SP_STORE_SINGLETON
            move-result-object v0
            const/4 v1, 0x1
            invoke-virtual {v0, v1}, $setVipSig
            invoke-static {}, $NOTIFY_SUB_STATE
            return-void
        """.trimIndent()

        fun findMutable(target: Pair<String, Method>?) = target?.let { (type, m) ->
            mutableClassDefBy(type).methods.first {
                it.name == m.name &&
                    it.returnType == m.returnType &&
                    it.parameterTypes.map(CharSequence::toString) == m.parameterTypes.map(CharSequence::toString)
            }
        }

        val notifyHub = findMutable(notifyHubTarget)
            ?: throw PatchException("Block Blast Unlock VIP: could not find notifySubStateUpdate hub")
        notifyHub.addInstructions(0, setVipAndNotify)

        val serverParser = findMutable(serverParserTarget)
            ?: throw PatchException("Block Blast Unlock VIP: could not find subscription response parser")
        serverParser.addInstructions(
            0,
            """
                invoke-static {}, $SP_STORE_SINGLETON
                move-result-object v0
                const/4 v1, 0x1
                invoke-virtual {v0, v1}, $setVipSig
                const/4 v0, 0x0
                return v0
            """.trimIndent(),
        )

        findMutable(purchaseHandlerTarget)?.addInstructions(0, setVipAndNotify)
    }
}

/**
 * Disables ALL ads (banner, interstitial, app-open, rewarded, native) across every bundled ad SDK
 * in Block Blast! (AppLovin MAX, Google AdMob/AdManager, ByteDance Pangle, Unity Ads, IronSource,
 * InMobi, Vungle/Liftoff, Meta Audience Network, Bigo Ads).
 */
@Suppress("unused")
val blockBlastRemoveAdsPatch = patch(
    name = "Remove ads",
    description = "Blocks all ads (interstitial, banner, app-open, rewarded, native) across all bundled ad SDKs in Block Blast!.",
    default = true,
) {
    compatibleWith(COMPATIBILITY_BLOCK_BLAST)

    execute {
        val voidStubs = mapOf(
            // AppLovin MAX
            "Lcom/applovin/mediation/ads/MaxInterstitialAd;" to setOf("showAd", "loadAd"),
            "Lcom/applovin/mediation/ads/MaxAppOpenAd;" to setOf("showAd", "loadAd"),
            "Lcom/applovin/mediation/ads/MaxRewardedAd;" to setOf("showAd", "loadAd"),
            "Lcom/applovin/mediation/ads/MaxAdView;" to setOf("loadAd", "startAutoRefresh"),
            // Google AdMob & Ad Manager
            "Lcom/google/android/gms/ads/interstitial/InterstitialAd;" to setOf("load", "show"),
            "Lcom/google/android/gms/ads/admanager/AdManagerInterstitialAd;" to setOf("load", "show"),
            "Lcom/google/android/gms/ads/admanager/AdManagerAdView;" to setOf("loadAd"),
            "Lcom/google/android/gms/ads/appopen/AppOpenAd;" to setOf("load", "show"),
            "Lcom/google/android/gms/ads/rewarded/RewardedAd;" to setOf("load", "show"),
            "Lcom/google/android/gms/ads/rewardedinterstitial/RewardedInterstitialAd;" to setOf("load", "show"),
            "Lcom/google/android/gms/ads/BaseAdView;" to setOf("loadAd"),
            // ByteDance Pangle (TikTok Ads)
            "Lcom/bytedance/sdk/openadsdk/api/interstitial/PAGInterstitialAd;" to setOf("loadAd", "show"),
            "Lcom/bytedance/sdk/openadsdk/api/open/PAGAppOpenAd;" to setOf("loadAd", "show"),
            "Lcom/bytedance/sdk/openadsdk/api/reward/PAGRewardedAd;" to setOf("loadAd", "show"),
            // Unity Ads
            "Lcom/unity3d/ads/UnityAds;" to setOf("load", "show"),
            // IronSource
            "Lcom/ironsource/mediationsdk/IronSource;" to setOf(
                "showInterstitial",
                "loadInterstitial",
                "showRewardedVideo",
                "loadRewardedVideo",
            ),
            // InMobi
            "Lcom/inmobi/ads/InMobiInterstitial;" to setOf("load", "loadAdUnit", "show"),
            "Lcom/inmobi/ads/InMobiBanner;" to setOf("load"),
            // Vungle / Liftoff
            "Lcom/vungle/ads/BaseFullscreenAd;" to setOf("load", "play"),
            "Lcom/vungle/ads/VungleBannerView;" to setOf("load"),
            "Lcom/vungle/ads/BannerAd;" to setOf("load"),
            // Meta / Facebook Audience Network
            "Lcom/facebook/ads/AdView;" to setOf("loadAd"),
            "Lcom/facebook/ads/InterstitialAd;" to setOf("loadAd", "show"),
            "Lcom/facebook/ads/RewardedVideoAd;" to setOf("loadAd", "show"),
            "Lcom/facebook/ads/RewardedInterstitialAd;" to setOf("loadAd", "show"),
            "Lcom/facebook/ads/NativeAdBase;" to setOf("loadAd", "downloadMedia"),
            "Lcom/facebook/ads/NativeAdsManager;" to setOf("loadAds"),
            // Bigo Ads
            "Lsg/bigo/ads/api/InterstitialAd;" to setOf("show"),
            "Lsg/bigo/ads/api/SplashAd;" to setOf("show", "showInAdContainer"),
        )

        val falseStubs = mapOf(
            "Lcom/applovin/mediation/ads/MaxInterstitialAd;" to setOf("isReady"),
            "Lcom/applovin/mediation/ads/MaxAppOpenAd;" to setOf("isReady"),
            "Lcom/applovin/mediation/ads/MaxRewardedAd;" to setOf("isReady"),
            "Lcom/inmobi/ads/InMobiInterstitial;" to setOf("isReady"),
            "Lcom/ironsource/mediationsdk/IronSource;" to setOf(
                "isInterstitialReady",
                "isRewardedVideoAvailable",
            ),
            "Lcom/vungle/ads/BaseAd;" to setOf("canPlayAd"),
        )

        var patchedCount = 0
        for ((classType, methodNames) in voidStubs) {
            val mutableClass = mutableClassDefByOrNull(classType) ?: continue
            for (method in mutableClass.methods) {
                if (method.returnType == "V" && method.name in methodNames && method.implementation != null) {
                    method.addInstructions(0, "return-void")
                    patchedCount++
                }
            }
        }
        for ((classType, methodNames) in falseStubs) {
            val mutableClass = mutableClassDefByOrNull(classType) ?: continue
            for (method in mutableClass.methods) {
                if (method.returnType == "Z" && method.name in methodNames && method.implementation != null) {
                    method.addInstructions(
                        0,
                        """
                            const/4 v0, 0x0
                            return v0
                        """.trimIndent(),
                    )
                    patchedCount++
                }
            }
        }
        check(patchedCount > 0) { "Block Blast Remove ads: no ad SDK methods matched" }
    }
}
