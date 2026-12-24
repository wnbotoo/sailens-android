package com.sailens.camera

import org.junit.Assert.*
import org.junit.Test

class CameraBindingsTest {
    private val bindings = CameraBindings<String>()
    private val unbound = mutableListOf<List<String>>()
    private val first = CameraCharacteristicsSnapshot(
        cameraId = "back", capturedAtElapsedRealtimeNanos = 1, sensorOrientationDegrees = 90,
        timestampSource = CameraTimestampSource.UNKNOWN,
        lensIntrinsicCalibration = null, lensDistortion = null,
        lensPoseRotation = null, lensPoseTranslation = null,
        activeArray = null, preCorrectionActiveArray = null,
        pixelArrayWidth = null, pixelArrayHeight = null,
        physicalSizeWidthMm = null, physicalSizeHeightMm = null,
        availableFocalLengthsMm = emptyList(),
    )
    private val second = first.copy(capturedAtElapsedRealtimeNanos = 2)

    @Test
    fun closingAnOlderPreviewCannotTakeTheNewOneOrItsMetadataWithIt() {
        val old = bindings.acquire(listOf("old-preview", "old-analysis"), first) { unbound += it }
        val current = bindings.acquire(listOf("preview", "analysis"), second) { unbound += it }
        old()
        assertEquals(listOf(listOf("old-preview", "old-analysis")), unbound)
        assertSame(second, bindings.currentSnapshot())
        current()
        assertEquals(listOf("preview", "analysis"), unbound.last())
        assertNull(bindings.currentSnapshot())
    }

    @Test
    fun poppingTheNewOwnerRestoresTheRemainingBindingEvenAfterAMetadataFailure() {
        val old = bindings.acquire(listOf("old"), first) { unbound += it }
        val top = bindings.acquire(listOf("top"), null) { unbound += it }
        assertNull(bindings.currentSnapshot())
        top()
        assertEquals(listOf(listOf("top")), unbound)
        assertSame(first, bindings.currentSnapshot())
        old()
        assertNull(bindings.currentSnapshot())
    }

    @Test
    fun aRetainedUseCaseCanOnlyBeUnboundByItsLatestBinding() {
        val old = bindings.acquire(listOf("preview", "analysis"), first) { unbound += it }
        val current = bindings.acquire(listOf("analysis"), second) { unbound += it }
        old()
        old()
        assertEquals(listOf(listOf("preview")), unbound)
        assertSame(second, bindings.currentSnapshot())
        current()
        assertEquals(listOf("analysis"), unbound.last())
        assertNull(bindings.currentSnapshot())
    }
}
