package app.fluid.core.client

import app.fluid.core.ContractVersion

/** Connection lifecycle exposed to host applications. */
sealed interface CoreConnectionState {
    /** No Core service installed or bindable. Local defaults only; UI must degrade gracefully. */
    data object Unavailable : CoreConnectionState

    /** Bind in progress after [attempt] reconnect tries. */
    data class Connecting(val attempt: Int) : CoreConnectionState

    /** Bound and negotiated at [version]. */
    data class Connected(val version: ContractVersion) : CoreConnectionState

    /** Service process died; automatic reconnect scheduled. */
    data object Reconnecting : CoreConnectionState

    /** Negotiation failed: service speaks a required version we cannot satisfy. */
    data class Incompatible(val supportedByService: List<ContractVersion>) : CoreConnectionState
}

/** What the client should tell the app UI right now. */
val CoreConnectionState.usable: Boolean
    get() = this is CoreConnectionState.Connected
