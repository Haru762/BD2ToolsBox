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

    private fun readAsset(name: String): String {
        val candidates = listOf(
            File("src/main/assets/spine-viewer/$name"),
            File("app/src/main/assets/spine-viewer/$name")
        )
        return candidates.firstOrNull { it.isFile }?.readText()
            ?: error("Could not find spine-viewer/$name from ${File(".").absolutePath}")
    }
}
