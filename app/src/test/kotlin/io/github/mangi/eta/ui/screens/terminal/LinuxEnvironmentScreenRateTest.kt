package io.github.mangi.eta.ui.screens.terminal

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LinuxEnvironmentScreenRateTest {
    private var nowMs = 1_000L
    private val tracker = DownloadRateTracker { nowMs }

    @Test
    fun updateReturnsNullWhenTotalBytesIsNotPositive() {
        assertNull(tracker.update(downloadedBytes = 100L, totalBytes = 0L))
        assertNull(tracker.update(downloadedBytes = 100L, totalBytes = -1L))
    }

    @Test
    fun updateReturnsNullWhenDownloadedBytesIsNotPositive() {
        assertNull(tracker.update(downloadedBytes = 0L, totalBytes = 1_000L))
        assertNull(tracker.update(downloadedBytes = -5L, totalBytes = 1_000L))
    }

    @Test
    fun updateReturnsNullWhenDownloadAlreadyCompleted() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 1_000L))
        assertNull(tracker.update(downloadedBytes = 1_500L, totalBytes = 1_000L))
    }

    @Test
    fun firstSampleOnlyRecordsTheBaseline() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 1_000L

        val metrics = tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L)
        requireNotNull(metrics)
        assertEquals(2_000.0, metrics.bytesPerSec, 0.0001)
        assertEquals(4L, metrics.etaSeconds)
    }

    @Test
    fun updateReturnsNullWhenTheIntervalIsTooShort() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 299L
        assertNull(tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L))
    }

    @Test
    fun shortIntervalsDoNotAdvanceTheBaseline() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 100L
        assertNull(tracker.update(downloadedBytes = 2_000L, totalBytes = 11_000L))

        nowMs += 900L
        val metrics = tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L)
        requireNotNull(metrics)
        assertEquals(2_000.0, metrics.bytesPerSec, 0.0001)
        assertEquals(4L, metrics.etaSeconds)
    }

    @Test
    fun rateIsSmoothedAcrossSamples() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 1_000L
        val first = tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L)
        requireNotNull(first)
        assertEquals(2_000.0, first.bytesPerSec, 0.0001)

        nowMs += 1_000L
        val second = tracker.update(downloadedBytes = 5_000L, totalBytes = 11_000L)
        requireNotNull(second)
        assertEquals(2_000.0, second.bytesPerSec, 0.0001)
        assertEquals(3L, second.etaSeconds)
    }

    @Test
    fun smoothingWeightsNewSamplesAtThirtyPercent() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 20_000L))

        nowMs += 1_000L
        val first = tracker.update(downloadedBytes = 3_000L, totalBytes = 20_000L)
        requireNotNull(first)
        assertEquals(2_000.0, first.bytesPerSec, 0.0001)

        nowMs += 1_000L
        val second = tracker.update(downloadedBytes = 7_000L, totalBytes = 20_000L)
        requireNotNull(second)
        // 2000 * 0.7 + 4000 * 0.3 = 2600
        assertEquals(2_600.0, second.bytesPerSec, 0.0001)
        assertEquals(5L, second.etaSeconds)
    }

    @Test
    fun staleMetricsAreReturnedUntilTheNextUsableSample() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 1_000L
        val metrics = tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L)
        requireNotNull(metrics)

        nowMs += 100L
        assertEquals(metrics, tracker.update(downloadedBytes = 3_500L, totalBytes = 11_000L))
    }

    @Test
    fun resetClearsTheAccumulatedState() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 1_000L
        val metrics = tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L)
        requireNotNull(metrics)

        tracker.reset()
        assertNull(tracker.update(downloadedBytes = 4_000L, totalBytes = 11_000L))

        nowMs += 1_000L
        val afterReset = tracker.update(downloadedBytes = 6_000L, totalBytes = 11_000L)
        requireNotNull(afterReset)
        assertEquals(2_000.0, afterReset.bytesPerSec, 0.0001)
        assertEquals(2L, afterReset.etaSeconds)
    }

    @Test
    fun completedDownloadResetsTheTracker() {
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))

        nowMs += 1_000L
        requireNotNull(tracker.update(downloadedBytes = 3_000L, totalBytes = 11_000L))

        assertNull(tracker.update(downloadedBytes = 11_000L, totalBytes = 11_000L))

        nowMs += 1_000L
        assertNull(tracker.update(downloadedBytes = 1_000L, totalBytes = 11_000L))
    }

    @Test
    fun formatTransferRateUsesKilobytesBelowOneMegabyte() {
        assertEquals("0.0 KB/s", formatTransferRate(0.0))
        assertEquals("0.5 KB/s", formatTransferRate(512.0))
        assertEquals("1.0 KB/s", formatTransferRate(1_024.0))
        assertEquals("1.5 KB/s", formatTransferRate(1_536.0))
        assertEquals("512.0 KB/s", formatTransferRate(512.0 * 1_024.0))
    }

    @Test
    fun formatTransferRateUsesMegabytesAtOrAboveOneMegabyte() {
        assertEquals("1.0 MB/s", formatTransferRate(1_024.0 * 1_024.0))
        assertEquals("2.5 MB/s", formatTransferRate(2.5 * 1_024.0 * 1_024.0))
        assertEquals("10.0 MB/s", formatTransferRate(10.0 * 1_024.0 * 1_024.0))
    }

    @Test
    fun formatEtaUsesSecondsBelowOneMinute() {
        assertEquals("0s", formatEta(0L))
        assertEquals("1s", formatEta(1L))
        assertEquals("59s", formatEta(59L))
    }

    @Test
    fun formatEtaUsesMinutesAndSecondsBelowOneHour() {
        assertEquals("1m 0s", formatEta(60L))
        assertEquals("2m 5s", formatEta(125L))
        assertEquals("59m 59s", formatEta(3_599L))
    }

    @Test
    fun formatEtaUsesHoursAndMinutesFromOneHour() {
        assertEquals("1h 0m", formatEta(3_600L))
        assertEquals("2h 1m", formatEta(7_265L))
        assertEquals("24h 0m", formatEta(86_400L))
    }
}
