package app.fluid.core;

/**
 * Callback surface the client exposes to the service. The service treats every callback
 * call as untrusted input from the client process.
 */
oneway interface ICoreCallback {

    /** Delivers one bounded, versioned event envelope. */
    void onEvent(String serializedEnvelope);

    /** Signals that the agreed contract version changed or was invalidated. */
    void onContractChanged(int newVersionCode);

    /** Signals that the subscription was dropped (bounded delivery policy, service shutdown). */
    void onSubscriptionDropped(String reasonCode);
}
