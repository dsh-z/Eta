package io.github.mangi.eta.ui.state

import android.app.Application
import io.github.mangi.eta.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class ConsoleStoreTest {
    @Test
    fun successfulProbeEnablesConsole() = runBlocking {
        val store = createStore { true }
        store.probePtySupport()

        val state = store.awaitProbeResult(true)
        assertNull(state.ptyProbeError)
        assertFalse(state.fallbackToBlockTerminal)
    }

    @Test
    fun unsupportedPtyShowsFailureBeforeFallback() = runBlocking {
        val store = createStore { false }
        store.probePtySupport()

        val state = store.awaitProbeResult(false)
        assertEquals(
            RuntimeEnvironment.getApplication().getString(R.string.terminal_pty_unavailable),
            state.ptyProbeError,
        )
        assertFalse(state.fallbackToBlockTerminal)
    }

    @Test
    fun probeExceptionPreservesDiagnostic() = runBlocking {
        val failure = IllegalStateException("PTY probe failed")
        val store = createStore { throw failure }
        store.probePtySupport()

        assertEquals(failure.toString(), store.awaitProbeResult(false).ptyProbeError)
    }

    @Test
    fun retryRecoversFromProbeFailure() = runBlocking {
        var attempts = 0
        val store = createStore { ++attempts > 1 }
        store.probePtySupport()
        store.awaitProbeResult(false)

        store.retryPtyProbe()

        val state = store.awaitProbeResult(true)
        assertNull(state.ptyProbeError)
        assertFalse(state.fallbackToBlockTerminal)
    }

    @Test
    fun continueWithBlockTerminalSelectsFallback() = runBlocking {
        val store = createStore { false }
        store.probePtySupport()
        val failure = store.awaitProbeResult(false)

        store.continueWithBlockTerminal()

        assertTrue(store.uiState.value.fallbackToBlockTerminal)
        assertEquals(failure.ptySupported, store.uiState.value.ptySupported)
        assertEquals(failure.ptyProbeError, store.uiState.value.ptyProbeError)
    }

    private fun CoroutineScope.createStore(provider: () -> Boolean) =
        ConsoleStore(RuntimeEnvironment.getApplication(), this, ptyProbeProvider = provider)

    private suspend fun ConsoleStore.awaitProbeResult(supported: Boolean): ConsoleUiState =
        withTimeout(5_000) {
            uiState.first { it.ptySupported == supported && !it.probingPty }
        }
}
