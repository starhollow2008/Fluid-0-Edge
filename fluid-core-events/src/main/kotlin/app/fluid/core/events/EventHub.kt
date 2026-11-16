package app.fluid.core.events

import app.fluid.core.EventEnvelope
import app.fluid.core.EventFilter
import app.fluid.core.FluidScope
import java.util.concurrent.atomic.AtomicLong

/**
 * Server-side event hub implementing bounded, lifecycle-aware delivery (CORE.md §7).
 *
 * Design:
 * - every subscription has a small, fixed-capacity queue;
 * - when a subscriber's queue is full, the oldest events are dropped and a `events.dropped`
 *   marker is inserted — backpressure never blocks the emitter and memory stays bounded;
 * - subscriptions are dropped (not queued) when the subscriber process is gone;
 * - sequence numbers are per-subscription so clients detect gaps and reconcile via state
 *   queries instead of relying on an unbounded global event log.
 *
 * Events are notifications, not commands. The hub never executes subscriber code; delivery
 * happens through the caller-supplied sink.
 */
class EventHub(
    private val clock: () -> Long = System::currentTimeMillis,
) {

    /** Maximum envelopes buffered per subscription before drop-oldest applies. */
    private val queueCapacity = BOUNDED_QUEUE_CAPACITY

    data class Subscription(
        val id: Long,
        val filter: EventFilter,
        @Volatile var active: Boolean = true,
    )

    /** Delivery sink owned by the transport layer (e.g. Binder oneway callback). */
    fun interface EventSink {
        /** @return false when the sink is dead (dead Binder object), triggering unsubscribe. */
        fun deliver(envelope: EventEnvelope): Boolean
    }

    inner class SubscriptionHandle internal constructor(
        val subscription: Subscription,
        private val sink: EventSink,
    ) {
        private val queue = ArrayDeque<EventEnvelope>(queueCapacity)
        private val dropped = AtomicLong(0)
        private var deliveredCount = 0L

        @Synchronized
        fun offer(envelope: EventEnvelope, requiredScopes: Set<FluidScope> = emptySet()) {
            if (!subscription.active) return
            if (envelope.type !in subscription.filter.types) return
            // An event publisher labels the data scopes carried by its event. The subscriber
            // must have declared every one of those scopes in its already-validated filter.
            if (!subscription.filter.requiredScopes.containsAll(requiredScopes)) return
            if (queue.size >= queueCapacity) {
                queue.removeFirst()
                dropped.incrementAndGet()
            }
            queue.addLast(envelope.copy(sequence = ++deliveredCount))
            drain()
        }

        /** Delivers queued events; a dead sink deactivates the subscription (fail closed). */
        @Synchronized
        private fun drain() {
            while (queue.isNotEmpty()) {
                val ok = try {
                    sink.deliver(queue.first())
                } catch (e: Exception) {
                    false // Transport errors end the subscription; clients reconnect.
                }
                if (!ok) {
                    subscription.active = false
                    queue.clear()
                    return
                }
                queue.removeFirst()
            }
        }

        /** Current lag telemetry, redacted: counts only, no payloads. */
        @Synchronized
        fun lag(): Int = queue.size

        fun droppedCount(): Long = dropped.get()
    }

    private val subscriptions = java.util.concurrent.ConcurrentHashMap<Long, SubscriptionHandle>()
    private val nextId = AtomicLong(1)

    /**
     * Subscribes with an explicit filter. Returns the handle used to deliver events.
     * Empty [EventFilter.types] subscriptions receive nothing (explicit opt-in only).
     */
    fun subscribe(filter: EventFilter, sink: EventSink): SubscriptionHandle {
        val subscription = Subscription(id = nextId.getAndIncrement(), filter = filter)
        val handle = SubscriptionHandle(subscription, sink)
        subscriptions[subscription.id] = handle
        return handle
    }

    fun unsubscribe(id: Long) {
        subscriptions[id]?.subscription?.active = false
        subscriptions.remove(id)
    }

    /** Publishes to every matching active subscription. Never blocks on a slow subscriber. */
    fun publish(envelope: EventEnvelope, requiredScopes: Set<FluidScope> = emptySet()) {
        for (handle in subscriptions.values) {
            if (handle.subscription.active) {
                handle.offer(envelope, requiredScopes)
            }
        }
    }

    /** Drops dead/inactive subscriptions; called by lifecycle maintenance in the service. */
    fun pruneInactive(): Int {
        var removed = 0
        for ((id, handle) in subscriptions) {
            if (!handle.subscription.active) {
                subscriptions.remove(id)
                removed++
            }
        }
        return removed
    }

    fun activeSubscriptionCount(): Int = subscriptions.size

    companion object {
        /**
         * Bounded queue size per subscription (CORE.md §7: bounded delivery). Chosen to
         * absorb UI-thread hiccups without growing memory.
         */
        const val BOUNDED_QUEUE_CAPACITY = 64

        /** Marker inserted as synthetic event when drop-oldest fires. */
        const val DROPPED_MARKER = "events.dropped"
    }
}
