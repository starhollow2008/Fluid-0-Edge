package app.fluid.core.events

import app.fluid.core.ContractVersion
import app.fluid.core.EventEnvelope

/**
 * Client-side gap detection and reconciliation helper.
 *
 * The client tracks the highest sequence per event type. On gap (or reconnect), it issues a
 * state query (capability list refresh) rather than replaying a global event log, per
 * CORE.md §7 — events are notifications, state comes from queries.
 */
class EventReconciler {

    data class GapDetected(val type: String, val expected: Long, val actual: Long)

    private val lastSequence = HashMap<String, Long>()

    /**
     * Feeds one delivered envelope. Returns a [GapDetected] when a sequence gap was found
     * (caller should refresh state), or null when the stream is continuous.
     */
    @Synchronized
    fun onDelivered(envelope: EventEnvelope): GapDetected? {
        val key = envelope.type
        val previous = lastSequence[key]
        lastSequence[key] = envelope.sequence
        return if (previous != null && envelope.sequence > previous + 1) {
            GapDetected(key, previous + 1, envelope.sequence)
        } else {
            null
        }
    }

    /** Resets tracking after reconnect; sequences restart per service process lifetime. */
    @Synchronized
    fun reset() {
        lastSequence.clear()
    }

    /** Current last-seen sequence per type, for diagnostics. */
    @Synchronized
    fun snapshot(): Map<String, Long> = lastSequence.toMap()
}

/**
 * Builds the audit event emitted for authorization decisions (CORE.md §4/§6).
 * Payload carries stable codes only — no package names beyond caller classification,
 * no capability labels, no arguments.
 */
object AuditEventFactory {
    fun authorizationAudit(
        callerIsFirstParty: Boolean,
        decision: String,
        reasonCode: String,
        sequence: Long,
        nowMillis: Long,
    ): EventEnvelope = EventEnvelope(
        type = "authorization.audit",
        version = ContractVersion.CURRENT,
        sequence = sequence,
        emittedAtElapsedMillis = nowMillis,
        data = mapOf(
            "caller.class" to if (callerIsFirstParty) "first_party" else "third_party",
            "decision" to decision,
            "reason" to reasonCode,
        ),
    )
}
