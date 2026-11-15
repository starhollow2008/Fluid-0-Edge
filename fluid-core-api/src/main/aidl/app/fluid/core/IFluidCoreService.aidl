package app.fluid.core;

import app.fluid.core.ICoreCallback;

/**
 * Fluid Core service boundary. One Binder interface, small typed operations.
 *
 * Rules enforced service-side (never trusted from the client):
 * - caller identity (UID/package/signature) is verified on every call;
 * - Fluid scope checks run before any capability dispatch;
 * - payloads are bounded; large content moves by content URI or file descriptor;
 * - contract negotiation fails closed with a typed error, never a crash.
 */
interface IFluidCoreService {

    /** Returns the service contract version (major * 1000 + minor). Cheap, no checks. */
    int getServiceContractVersion();

    /**
     * Negotiates a contract version. Returns a positive agreed version code
     * (major * 1000 + minor), 0 if no common version exists (typed
     * UNSUPPORTED_VERSION error is then surfaced by the client library).
     */
    int negotiateContract(in int[] clientVersions);

    /** Lists capability descriptors visible to the caller. */
    List<String> listCapabilities();

    /** Returns one serialized CapabilityStatus, or null when unknown to the caller. */
    String getCapabilityStatus(String capabilityId);

    /**
     * Invokes a capability. Serialized CapabilityRequest in, serialized CapabilityResult out.
     * Synchronous only for fast LOCAL capabilities; long work returns a job envelope
     * through the result instead.
     */
    String invokeCapability(String capabilityId, String serializedRequest, ICoreCallback callback);

    /** Registers the callback for lifecycle-aware, bounded event delivery. */
    boolean subscribeEvents(in List<String> types, String requiredScopesJoined, ICoreCallback callback);

    /** Drops the caller's event subscription. */
    void unsubscribeEvents();
}
