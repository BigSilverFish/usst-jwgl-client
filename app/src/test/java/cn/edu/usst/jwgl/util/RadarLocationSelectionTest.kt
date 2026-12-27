package cn.edu.usst.jwgl.util

import org.junit.Assert.*
import org.junit.Test

class RadarLocationSelectionTest {
    private val now = 1_700_000_000_000L

    private fun device(ageMillis: Long = 0, accuracy: Double? = 20.0) = RollcallLocation(
        31.29, 121.55, CoordinateSystem.WGS84, "test/device", now - ageMillis, accuracy
    )

    @Test
    fun `empty selection cannot be submitted before a device fix`() {
        val selection = RadarLocationSelection()
        assertNull(selection.selected)
        assertNull(selection.snapshotForSubmission(now))
    }

    @Test
    fun `refresh and cancellation invalidate every previous request`() {
        val selection = RadarLocationSelection()
        val first = selection.beginDeviceRequest()
        val second = selection.beginDeviceRequest()
        assertFalse(selection.acceptDeviceLocation(first, device(), now))
        assertTrue(selection.acceptDeviceLocation(second, device(), now))

        val snapshot = selection.snapshotForSubmission(now)
        assertNotNull(snapshot)
        selection.cancelDeviceRequest()
        assertFalse(selection.acceptDeviceLocation(second, device(accuracy = 5.0), now))
        assertEquals(snapshot, selection.snapshotForSubmission(now))
    }

    @Test
    fun `starting a new request clears any previously accepted device fix`() {
        val selection = RadarLocationSelection()
        val first = selection.beginDeviceRequest()
        assertTrue(selection.acceptDeviceLocation(first, device(), now))
        assertNotNull(selection.snapshotForSubmission(now))

        val second = selection.beginDeviceRequest()
        assertNull(selection.selected)
        assertNull(selection.snapshotForSubmission(now))
        assertFalse(selection.acceptDeviceLocation(first, device(accuracy = 5.0), now))
        assertTrue(selection.acceptDeviceLocation(second, device(accuracy = 15.0), now))
        assertEquals(15.0, selection.snapshotForSubmission(now)?.accuracyMeters ?: 0.0, 0.0)
    }

    @Test
    fun `stale future inaccurate and unknown accuracy samples are rejected`() {
        val selection = RadarLocationSelection()
        val request = selection.beginDeviceRequest()
        val invalidSamples = listOf(
            device(RadarLocationSelection.MAX_DEVICE_AGE_MILLIS + 1),
            device(-1), device(accuracy = 101.0), device(accuracy = null),
            device(accuracy = 0.0), device(accuracy = Double.NaN),
            device().copy(latitude = Double.NaN),
            device().copy(coordinateSystem = CoordinateSystem.UNKNOWN)
        )
        invalidSamples.forEach { assertFalse(selection.acceptDeviceLocation(request, it, now)) }
        assertNull(selection.snapshotForSubmission(now))
    }

    @Test
    fun `coarse first result does not prevent a newer more accurate result`() {
        val selection = RadarLocationSelection()
        val request = selection.beginDeviceRequest()
        assertFalse(selection.acceptDeviceLocation(request, device(accuracy = 500.0), now))
        assertTrue(selection.acceptDeviceLocation(request, device(1000, 80.0), now))
        assertTrue(selection.acceptDeviceLocation(request, device(0, 10.0), now))
        assertFalse(selection.acceptDeviceLocation(request, device(0, 90.0), now))
        assertFalse(selection.acceptDeviceLocation(request, device(1000, 5.0), now))
        assertEquals(10.0, selection.snapshotForSubmission(now)?.accuracyMeters ?: 0.0, 0.0)
    }

    @Test
    fun `expired device position cannot be submitted`() {
        val selection = RadarLocationSelection()
        val request = selection.beginDeviceRequest()
        assertTrue(selection.acceptDeviceLocation(request, device(), now))
        assertNotNull(selection.snapshotForSubmission(now))
        assertNull(selection.snapshotForSubmission(now + RadarLocationSelection.MAX_DEVICE_AGE_MILLIS + 1))
    }

    @Test
    fun `WGS84 is converted to GCJ02 exactly once`() {
        val raw = device()
        val converted = raw.toGcj02()!!
        val expected = CoordinateUtils.wgs84ToGcj02(raw.latitude, raw.longitude)
        assertEquals(CoordinateSystem.GCJ02, converted.coordinateSystem)
        assertEquals(expected.first, converted.latitude, 0.0)
        assertEquals(expected.second, converted.longitude, 0.0)
        assertSame(converted, converted.toGcj02())
    }
}
