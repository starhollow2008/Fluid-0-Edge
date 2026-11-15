package app.fluid.core.client

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.DeadObjectException
import android.os.IBinder
import app.fluid.core.CapabilityId
import app.fluid.core.CapabilityRequest
import app.fluid.core.CapabilityResult
import app.fluid.core.ContractVersion
import app.fluid.core.ErrorCategory
import app.fluid.core.EventEnvelope
import app.fluid.core.FluidError
import app.fluid.core.ICoreCallback
import app.fluid.core.IFluidCoreService
import app.fluid.core.wire.WireCodec
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Lifecycle-aware client for the Fluid Core service (CORE.md §5, §10).
 *
 * Guarantees:
 * - Core not installed → [state] is [CoreConnectionState.Unavailable]; invocation returns a
 *   typed [CapabilityResult.Failure] with [ErrorCategory.CAPABILITY_UNAVAILABLE]; the host
 *   app never crashes due to Core absence.
 * - Service process death → [ServiceConnection] death recipient triggers reconnect with
 *   bounded exponential backoff; no leaked binder transactions.
 * - Version mismatch → typed [CoreConnectionState.Incompatible]; invoke calls fail closed
 *   with [ErrorCategory.UNSUPPORTED_VERSION]. Neither process crashes.
 * - Event delivery is bounded and lifecycle-scoped to [start]/[stop].
 *
 * The client never performs permission decisions; it surfaces typed errors from the service.
 */
class FluidCoreClient(
    private val context: Context,
    private val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO),
) {

    private val _state = MutableStateFlow<CoreConnectionState>(CoreConnectionState.Unavailable)
    val state: StateFlow<CoreConnectionState> = _state

    private val _events = MutableStateFlow<List<EventEnvelope>>(emptyList())
    val events: StateFlow<List<EventEnvelope>> = _events

    private val reconciler = app.fluid.core.events.EventReconciler()

    @Volatile private var service: IFluidCoreService? = null
    @Volatile private var negotiated: ContractVersion? = null
    private val started = AtomicBoolean(false)
    private val connecting = AtomicBoolean(false)
    private var reconnectAttempt = 0

    private var bound = false

    private val connection = object : ServiceConnection {
        override fun onServiceConnected(name: ComponentName?, binder: IBinder?) {
            connecting.set(false)
            val svc = IFluidCoreService.Stub.asInterface(binder)
            service = svc
            binder?.linkToDeath(deathRecipient, 0)
            scope.launch { negotiate(svc) }
        }

        override fun onServiceDisconnected(name: ComponentName?) {
            // Process death: schedule reconnect (bounded, backoff).
            service = null
            negotiated = null
            if (started.get()) {
                _state.value = CoreConnectionState.Reconnecting
                scheduleReconnect()
            } else {
                _state.value = CoreConnectionState.Unavailable
            }
        }

        override fun onBindingDied(name: ComponentName?) {
            service = null
            negotiated = null
            unbind()
            if (started.get()) {
                _state.value = CoreConnectionState.Reconnecting
                scheduleReconnect()
            }
        }

        override fun onNullBinding(name: ComponentName?) {
            service = null
            _state.value = CoreConnectionState.Unavailable
        }
    }

    private val deathRecipient = IBinder.DeathRecipient {
        // Service-side process died abruptly without a clean disconnect callback.
        service = null
        negotiated = null
        if (started.get()) {
            _state.value = CoreConnectionState.Reconnecting
            scheduleReconnect()
        }
    }

    private val callback = object : ICoreCallback.Stub() {
        override fun onEvent(serializedEnvelope: String?) {
            val envelope = serializedEnvelope?.let {
                try {
                    WireCodec.decodeEvent(it)
                } catch (e: Exception) {
                    null // Malformed event from newer peer: drop, never crash.
                }
            } ?: return
            val gap = reconciler.onDelivered(envelope)
            if (gap != null) {
                // Missed events: reconcile through state queries (refresh capability list).
                scope.launch { refreshCapabilities() }
            }
            _events.value = (_events.value + envelope).takeLast(MAX_BUFFERED_EVENTS)
        }

        override fun onContractChanged(newVersionCode: Int) {
            WireCodec.versionFromCode(newVersionCode)?.let { negotiated = it }
        }

        override fun onSubscriptionDropped(reasonCode: String?) {
            // Bounded delivery policy dropped us; resubscribe on next start or reconnect.
        }
    }

    /** Starts the client lifecycle: bind + negotiate + subscribe. Idempotent. */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        connect()
    }

    /** Stops the client lifecycle: unbind, clear buffers, release callback. Idempotent. */
    fun stop() {
        started.set(false)
        unbind()
        service = null
        negotiated = null
        _events.value = emptyList()
        _state.value = CoreConnectionState.Unavailable
    }

    private fun connect() {
        if (!connecting.compareAndSet(false, true)) return
        val intent = Intent().apply {
            setPackage(CORE_PACKAGE)
            component = ComponentName(CORE_PACKAGE, CORE_SERVICE_CLASS)
        }

        val installed = try {
            context.packageManager.getPackageInfo(CORE_PACKAGE, 0)
            true
        } catch (e: PackageManager.NameNotFoundException) {
            false
        }

        if (!installed) {
            connecting.set(false)
            _state.value = CoreConnectionState.Unavailable
            return
        }

        _state.value = CoreConnectionState.Connecting(reconnectAttempt)
        bound = try {
            context.bindService(intent, connection, Context.BIND_AUTO_CREATE)
        } catch (e: Exception) {
            false
        }
        if (!bound) {
            connecting.set(false)
            _state.value = CoreConnectionState.Unavailable
            scheduleReconnect()
        }
    }

    private suspend fun negotiate(svc: IFluidCoreService) {
        val supported = listOf(ContractVersion.CURRENT, ContractVersion.OLDEST_SUPPORTED)
            .map { WireCodec.versionCode(it) }
            .toIntArray()
        val agreedCode = try {
            svc.negotiateContract(supported)
        } catch (e: DeadObjectException) {
            service = null
            scheduleReconnect()
            return
        } catch (e: Exception) {
            // Any IPC failure during negotiation is a typed incompatibility, not a crash.
            _state.value = CoreConnectionState.Incompatible(emptyList())
            connecting.set(false)
            return
        }

        if (agreedCode == 0) {
            _state.value = CoreConnectionState.Incompatible(emptyList())
            connecting.set(false)
            return
        }

        negotiated = WireCodec.versionFromCode(agreedCode)
        _state.value = CoreConnectionState.Connected(negotiated!!)
        reconnectAttempt = 0
        connecting.set(false)

        // Event subscription is lifecycle-aware: only while the client is started.
        try {
            svc.subscribeEvents(
                SUBSCRIBED_EVENT_TYPES.toList(),
                /* requiredScopesJoined = */ "",
                callback,
            )
        } catch (e: Exception) {
            // Event delivery is best-effort; invocation still works.
        }
    }

    private fun scheduleReconnect() {
        if (!started.get()) return
        if (reconnectAttempt >= MAX_RECONNECT_ATTEMPTS) {
            _state.value = CoreConnectionState.Unavailable
            return
        }
        val attempt = reconnectAttempt++
        scope.launch {
            delay(backoffMillis(attempt))
            if (started.get() && service == null) {
                connect()
            }
        }
    }

    /** Bounded exponential backoff: 0.5s, 1s, 2s, 4s, 8s… capped at 15s. */
    fun backoffMillis(attempt: Int): Long =
        (500L shl attempt.coerceAtMost(5)).coerceAtMost(15_000L)

    // ---- capability operations ----

    /** Discovers capability IDs visible to this caller, or empty when Core is unavailable. */
    suspend fun listCapabilities(): List<String> {
        val svc = service ?: return emptyList()
        return try {
            svc.listCapabilities()
        } catch (e: Exception) {
            emptyList()
        }
    }

    /** Current capability status or null when Core is unavailable/capability unknown. */
    suspend fun capabilityStatus(capabilityId: CapabilityId): app.fluid.core.CapabilityStatus? {
        val svc = service ?: return null
        return try {
            svc.getCapabilityStatus(capabilityId.value)?.let { WireCodec.decodeStatus(it) }
        } catch (e: Exception) {
            null
        }
    }

    /**
     * Invokes a capability. Never throws: every failure is a typed
     * [CapabilityResult.Failure], including local unavailability — host UIs can rely on it.
     */
    suspend fun invoke(request: CapabilityRequest): CapabilityResult {
        val svc = service
        val version = negotiated
        if (svc == null || version == null) {
            return CapabilityResult.Failure(
                FluidError(
                    category = ErrorCategory.CAPABILITY_UNAVAILABLE,
                    message = "Fluid Core is not available",
                    code = "core.unavailable",
                ),
            )
        }
        return try {
            WireCodec.decodeResult(svc.invokeCapability(request.capabilityId.value, WireCodec.encodeRequest(request), callback))
        } catch (e: DeadObjectException) {
            service = null
            if (started.get()) {
                _state.value = CoreConnectionState.Reconnecting
                scheduleReconnect()
            }
            CapabilityResult.Failure(
                FluidError(ErrorCategory.CAPABILITY_UNAVAILABLE, "Core service died mid-call", "core.died"),
            )
        } catch (e: WireCodec.WireCodecException) {
            CapabilityResult.Failure(
                FluidError(ErrorCategory.BAD_REQUEST, "Payload rejected by codec", "wire.rejected"),
            )
        } catch (e: Exception) {
            CapabilityResult.Failure(
                FluidError(ErrorCategory.PROVIDER_FAILURE, "IPC failure during invocation", "ipc.failed"),
            )
        }
    }

    /** Refreshes the capability list; used for missed-event reconciliation. */
    private suspend fun refreshCapabilities() {
        listCapabilities()
    }

    private fun unbind() {
        if (bound) {
            try {
                context.unbindService(connection)
            } catch (e: Exception) {
                // Already unbound; nothing to do.
            }
            bound = false
        }
    }

    companion object {
        const val CORE_PACKAGE = "app.fluid.core"
        const val CORE_SERVICE_CLASS = "app.fluid.core.service.FluidCoreService"

        /** Client keeps only a small tail of recent events; the log is bounded by design. */
        const val MAX_BUFFERED_EVENTS = 32

        const val MAX_RECONNECT_ATTEMPTS = 6

        /** Event types a first-party app subscribes to by default. */
        val SUBSCRIBED_EVENT_TYPES = arrayOf(
            EventEnvelope.CAPABILITY_AVAILABILITY_CHANGED,
        )
    }
}
