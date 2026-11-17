package app.fluid.ai.memory

import java.util.concurrent.atomic.AtomicBoolean

enum class MemoryAdmissionRejection {
    INCOMPLETE_ESTIMATE,
    INSUFFICIENT_BUDGET,
}

sealed interface MemoryAdmissionDecision {
    data class Reserved(
        val reservation: MemoryReservation,
        val availableBudgetBytes: Long,
        val reservedAfterBytes: Long,
    ) : MemoryAdmissionDecision

    data class Rejected(
        val reason: MemoryAdmissionRejection,
        val requiredBytes: Long?,
        val availableBytes: Long,
        val missingComponents: Set<MemoryComponent> = emptySet(),
    ) : MemoryAdmissionDecision
}

data class ReservedModelMemory(
    val reservationId: Long,
    val modelId: String,
    val bytes: Long,
)

data class MemoryReservationSnapshot(
    val budgetBytes: Long,
    val reservedBytes: Long,
    val remainingBytes: Long,
    val reservations: List<ReservedModelMemory>,
)

/**
 * Serializes memory admission across concurrent model loads. The reservation is acquired before
 * the backend is allowed to allocate and must be closed after unload, load failure or cancellation.
 */
class MemoryReservationManager(
    private val snapshotProvider: () -> DeviceMemorySnapshot,
) {
    private val lock = Any()
    private val entries = linkedMapOf<Long, ReservedModelMemory>()
    private var nextId = 1L
    private var reservedBytes = 0L

    fun reserve(
        result: MemoryEstimateResult,
        currentSnapshot: DeviceMemorySnapshot? = null,
    ): MemoryAdmissionDecision {
        val estimate = when (result) {
            is MemoryEstimateResult.Complete -> result.estimate
            is MemoryEstimateResult.Incomplete -> {
                val budget = (currentSnapshot ?: snapshotProvider()).inferenceBudgetBytes()
                return MemoryAdmissionDecision.Rejected(
                    reason = MemoryAdmissionRejection.INCOMPLETE_ESTIMATE,
                    requiredBytes = null,
                    availableBytes = budget,
                    missingComponents = result.missingComponents,
                )
            }
        }
        val currentBudget = (currentSnapshot ?: snapshotProvider()).inferenceBudgetBytes()

        return synchronized(lock) {
            val available = (currentBudget - reservedBytes).coerceAtLeast(0L)
            if (estimate.requiredInferenceBytes > available) {
                return@synchronized MemoryAdmissionDecision.Rejected(
                    reason = MemoryAdmissionRejection.INSUFFICIENT_BUDGET,
                    requiredBytes = estimate.requiredInferenceBytes,
                    availableBytes = available,
                )
            }

            val id = nextId++
            val reservation = ReservedModelMemory(
                reservationId = id,
                modelId = estimate.modelId,
                bytes = estimate.requiredInferenceBytes,
            )
            entries[id] = reservation
            reservedBytes = Math.addExact(reservedBytes, reservation.bytes)
            MemoryAdmissionDecision.Reserved(
                reservation = MemoryReservation(id, reservation.bytes, ::release),
                availableBudgetBytes = currentBudget,
                reservedAfterBytes = reservedBytes,
            )
        }
    }

    fun snapshot(): MemoryReservationSnapshot {
        val budget = snapshotProvider().inferenceBudgetBytes()
        return synchronized(lock) {
            MemoryReservationSnapshot(
                budgetBytes = budget,
                reservedBytes = reservedBytes,
                remainingBytes = (budget - reservedBytes).coerceAtLeast(0L),
                reservations = entries.values.toList(),
            )
        }
    }

    private fun release(id: Long): Boolean = synchronized(lock) {
        val removed = entries.remove(id) ?: return@synchronized false
        reservedBytes -= removed.bytes
        true
    }
}

/** A one-shot lease. Repeated close calls are safe and never release another model's reservation. */
class MemoryReservation internal constructor(
    val id: Long,
    val reservedBytes: Long,
    private val releaseAction: (Long) -> Boolean,
) : AutoCloseable {
    private val closed = AtomicBoolean(false)

    val isClosed: Boolean
        get() = closed.get()

    override fun close() {
        if (closed.compareAndSet(false, true)) releaseAction(id)
    }
}
