package com.bd2toolsbox.feature.preview

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

class SpinePreviewContractTest {
    @Test
    fun previewKeepsFramingAndNativeQuickActionsContract() {
        val html = readAsset("preview.html")
        val renderer = readAsset("preview_renderer.js")

        assertTrue(Regex("""id="zoom"[^>]*max="1500"""").containsMatchIn(html))
        assertTrue(html.contains("""id="framing-mode""""))
        assertTrue(html.contains("""id="rotate-screen""""))
        assertTrue(html.contains("""id="close-preview""""))
        assertTrue(renderer.contains("Math.min(15,"))
        assertTrue(
            renderer.indexOf("_noneblack") in 0 until renderer.indexOf("const nonMatte =")
        )
        assertTrue(renderer.contains("function computeFraming("))
        assertTrue(
            renderer.contains("setToSetupPose") ||
                renderer.contains("setBonesToSetupPose")
        )
        assertTrue(renderer.contains("bd2preview://rotate"))
        assertTrue(renderer.contains("bd2preview://close"))
    }

    @Test
    fun pixiLoadsItsCspAdapterBeforeTheLegacyRuntime() {
        val renderer = readAsset("preview_renderer.js")
        assertTrue(asset("js/pixi-unsafe-eval.min.js").isFile)
        assertTrue(readAsset("preview.html").contains("script-src file:;"))
        assertTrue(
            Regex(
                """if \(!use42\) \{\s*await loadScript\('\./js/pixi\.min\.js'\);\s*""" +
                    """await loadScript\('\./js/pixi-unsafe-eval\.min\.js'\);\s*\}\s*await loadScript\(runtimeUrl"""
            ).containsMatchIn(renderer)
        )
    }

    @Test
    fun framingInitializesOnlyUninitializedRegionOffsetsBeforeComputingVertices() {
        val framing = readAsset("preview_renderer.js").substringAfter("function computeFraming(")
            .substringBefore("const zoom =")
        assertTrue(
            Regex(
                """if \(att\.offset && att\.offset\.length === 8 && att\.offset\.every\(v => v === 0\)\) \{\s*""" +
                    """if \(typeof att\.updateOffset === 'function'\) \{\s*""" +
                    """try \{ att\.updateOffset\(\); \} catch \(_\) \{\}\s*\} """ +
                    """else if \(typeof att\.updateRegion === 'function'\) \{\s*""" +
                    """try \{ att\.updateRegion\(\); \} catch \(_\) \{\}\s*\}\s*\}\s*att\.computeWorldVertices"""
            ).containsMatchIn(framing)
        )
    }

    private fun readAsset(name: String): String = asset(name).readText()

    private fun asset(name: String): File {
        val candidates = listOf(
            File("src/main/assets/spine-viewer/$name"),
            File("app/src/main/assets/spine-viewer/$name")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not find spine-viewer/$name from ${File(".").absolutePath}")
    }
}
