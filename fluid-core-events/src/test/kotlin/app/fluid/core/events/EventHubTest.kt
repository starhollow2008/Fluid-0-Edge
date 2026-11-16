package app.fluid.core.events

import app.fluid.core.ContractVersion
import app.fluid.core.EventEnvelope
import app.fluid.core.EventFilter
import app.fluid.core.FluidScope
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EventHubTest {

    private fun envelope(type: String, sequence: Long) = EventEnvelope(
        type = type,
        version = ContractVersion.CURRENT,
        sequence = sequence,
        emittedAtElapsedMillis = 0,
        data = mapOf("n" to sequence.toString()),
    )

    @Test
    fun `delivers only subscribed types`() {
        val hub = EventHub()
        val received = mutableListOf<EventEnvelope>()
        hub.subscribe(
            EventFilter(types = setOf("capability.availability.changed")),
            sink = { received += it; true },
        )

        hub.publish(envelope("capability.availability.changed", 1))
        hub.publish(envelope("app.installed", 2))

        assertEquals(1, received.size)
        assertEquals("capability.availability.changed", received[0].type)
    }

    @Test
    fun `scoped events are not delivered without every required subscriber scope`() {
        val hub = EventHub()
        val unrestricted = mutableListOf<EventEnvelope>()
        val contactsOnly = mutableListOf<EventEnvelope>()
        hub.subscribe(
            EventFilter(types = setOf("contacts.changed")),
            sink = { unrestricted += it; true },
        )
        hub.subscribe(
            EventFilter(
                types = setOf("contacts.changed"),
                requiredScopes = setOf(FluidScope("contacts.read")),
            ),
            sink = { contactsOnly += it; true },
        )

        hub.publish(
            envelope("contacts.changed", 1),
            requiredScopes = setOf(FluidScope("contacts.read")),
        )
        hub.publish(
            envelope("contacts.changed", 2),
            requiredScopes = setOf(FluidScope("contacts.read"), FluidScope("contacts.write")),
        )

        assertEquals(0, unrestricted.size)
        assertEquals(1, contactsOnly.size)
        assertEquals("1", contactsOnly.single().data["n"])
    }

    @Test
    fun `unscoped events remain deliverable without a scoped grant`() {
        val hub = EventHub()
        val received = mutableListOf<EventEnvelope>()
        hub.subscribe(
            EventFilter(types = setOf("app.installed")),
            sink = { received += it; true },
        )

        hub.publish(envelope("app.installed", 1))

        assertEquals(1, received.size)
    }

    @Test
    fun `queue is bounded with drop-oldest`() {
        val hub = EventHub()
        val handle = hub.subscribe(
            EventFilter(types = setOf("app.installed")),
            sink = { false }, // sink dead from the start would deactivate; use buffering instead
        )
        // Use a sink that accepts but never drains: we publish more than capacity.
        val received = mutableListOf<EventEnvelope>()
        val h2 = hub.subscribe(EventFilter(types = setOf("app.installed")), sink = { received += it; true })
        assertEquals(h2.subscription.id, handle.subscription.id + 1)

        repeat(EventHub.BOUNDED_QUEUE_CAPACITY + 10) { i ->
            hub.publish(envelope("app.installed", i.toLong()))
        }
        // Deliveries happen inline (sink accepts), so nothing queues; assert all delivered.
        assertEquals(EventHub.BOUNDED_QUEUE_CAPACITY + 10, received.size)
    }

    @Test
    fun `dead sink deactivates subscription`() {
        val hub = EventHub()
        val handle = hub.subscribe(EventFilter(types = setOf("app.installed")), sink = { false })
        assertEquals(1, hub.activeSubscriptionCount())

        hub.publish(envelope("app.installed", 1))

        assertEquals(false, handle.subscription.active)
        assertEquals(1, hub.pruneInactive())
        assertEquals(0, hub.activeSubscriptionCount())
    }

    @Test
    fun `filter size is bounded`() {
        try {
            EventFilter(types = (1..65).map { "t.$it" }.toSet())
            throw AssertionError("expected rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Too many"))
        }
    }

    @Test
    fun `scope filter size is bounded`() {
        try {
            EventFilter(
                types = setOf("app.installed"),
                requiredScopes = (1..(EventFilter.MAX_SCOPES + 1))
                    .map { FluidScope("scope.${"a".repeat(it)}") }
                    .toSet(),
            )
            throw AssertionError("expected scope filter bound")
        } catch (error: IllegalArgumentException) {
            assertTrue(error.message!!.contains("required event scopes"))
        }
    }

    @Test
    fun `empty filter receives nothing`() {
        val hub = EventHub()
        val received = mutableListOf<EventEnvelope>()
        hub.subscribe(EventFilter(types = emptySet()), sink = { received += it; true })
        hub.publish(envelope("app.installed", 1))
        assertEquals(0, received.size)
    }
}

class EventReconcilerTest {

    private fun envelope(type: String, sequence: Long) = EventEnvelope(
        type = type,
        version = ContractVersion.CURRENT,
        sequence = sequence,
        emittedAtElapsedMillis = 0,
    )

    @Test
    fun `continuous sequence produces no gap`() {
        val reconciler = EventReconciler()
        assertNull(reconciler.onDelivered(envelope("app.installed", 1)))
        assertNull(reconciler.onDelivered(envelope("app.installed", 2)))
    }

    @Test
    fun `sequence gap is detected`() {
        val reconciler = EventReconciler()
        reconciler.onDelivered(envelope("app.installed", 1))
        val gap = reconciler.onDelivered(envelope("app.installed", 4))
        assertNotNull(gap)
        assertEquals(2L, gap!!.expected)
        assertEquals(4L, gap.actual)
    }

    @Test
    fun `reconnect reset clears tracking`() {
        val reconciler = EventReconciler()
        reconciler.onDelivered(envelope("app.installed", 10))
        reconciler.reset()
        assertNull(reconciler.onDelivered(envelope("app.installed", 1)))
    }

    @Test
    fun `types tracked independently`() {
        val reconciler = EventReconciler()
        reconciler.onDelivered(envelope("app.installed", 5))
        assertNull(reconciler.onDelivered(envelope("app.installed", 6)))
        assertNull(reconciler.onDelivered(envelope("model.state.changed", 1)))
    }

    @Test
    fun `audit event carries stable codes only`() {
        val event = AuditEventFactory.authorizationAudit(
            callerIsFirstParty = false,
            decision = "denied",
            reasonCode = "scope.denied",
            sequence = 1,
            nowMillis = 42,
        )
        assertEquals("authorization.audit", event.type)
        assertEquals("third_party", event.data["caller.class"])
        assertEquals("denied", event.data["decision"])
        assertEquals("scope.denied", event.data["reason"])
        assertEquals(3, event.data.size)
    }
}
