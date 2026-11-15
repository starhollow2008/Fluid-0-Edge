package app.fluid.core.client

import android.content.Context
import app.fluid.core.ContractVersion
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FluidCoreClientTest {

    private lateinit var context: Context
    private val dispatcher = StandardTestDispatcher()
    private val testScope = TestScope(dispatcher)

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        Dispatchers.setMain(dispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun newClient(): FluidCoreClient =
        FluidCoreClient(context, testScope.backgroundScope)

    @Test
    fun `core not installed yields unavailable state and typed failure`() {
        val client = newClient()
        client.start()
        testScope.testScheduler.advanceUntilIdle()

        assertEquals(CoreConnectionState.Unavailable, client.state.value)
        assertFalse(client.state.value.usable)
    }

    @Test
    fun `invoke without connection returns typed unavailability`() = kotlinx.coroutines.test.runTest {
        val client = newClient()
        val request = app.fluid.core.CapabilityRequest(app.fluid.core.CapabilityId("fluid.sample.echo"))

        val result = client.invoke(request)

        val failure = result as app.fluid.core.CapabilityResult.Failure
        assertEquals(app.fluid.core.ErrorCategory.CAPABILITY_UNAVAILABLE, failure.error.category)
        assertEquals("core.unavailable", failure.error.code)
    }

    @Test
    fun `backoff grows monotonically and caps`() {
        val client = newClient()
        val values = (0..8).map { client.backoffMillis(it) }
        assertEquals(
            listOf(500L, 1000L, 2000L, 4000L, 8000L, 15000L, 15000L, 15000L, 15000L),
            values,
        )
    }

    @Test
    fun `connection state usable only when connected`() {
        assertFalse(CoreConnectionState.Unavailable.usable)
        assertFalse(CoreConnectionState.Connecting(0).usable)
        assertFalse(CoreConnectionState.Reconnecting.usable)
        assertFalse(CoreConnectionState.Incompatible(emptyList()).usable)
        assertTrue(CoreConnectionState.Connected(ContractVersion.CURRENT).usable)
    }

    @Test
    fun `listCapabilities without core is empty not throwing`() = kotlinx.coroutines.test.runTest {
        val client = newClient()
        val result = client.listCapabilities()
        assertTrue(result.isEmpty())
    }
}
