package com.sailens.guidance.world

import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardOpenOption.CREATE_NEW

/** Optional export of synthetic camera buffers. The model runs separately on the host. */
class DepthInputsTest {
    @Test
    fun currentBuffers() {
        val root = System.getenv("SAILENS_EXPORT_LUMA")?.let(::File)
        val cases = VisualHistoryTest().cases
        check(cases.size == 38)
        for (seed in listOf(13, 71, 137, 223)) {
            val scene = TexturedScene(seed)
            val solid = scene.render(cases.single { it.id == "x10" }, true)
            val flat = scene.render(cases.single { it.id == "print" }, true)
            check(scene.buffer(solid).contentEquals(scene.buffer(flat)))
            if (root == null) continue
            for (case in cases) {
                val bytes = scene.buffer(scene.render(case, true))
                Files.write(File(root, "$seed-" + case.id + ".y").toPath(), bytes, CREATE_NEW)
            }
        }
    }
}
