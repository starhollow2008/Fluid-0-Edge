package app.fluid.core

/**
 * Hard bounds for Binder payloads. Binder transactions fail above ~1 MiB shared across the
 * process; these limits keep the boundary well inside that envelope and force large content
 * through content URIs or file descriptors (see CORE.md §5).
 */
object PayloadLimits {
    /** Maximum serialized size of one request or response crossing Binder. */
    const val MAX_BINDER_PAYLOAD_BYTES: Int = 192 * 1024

    /** Maximum number of entries in a structured string map payload. */
    const val MAX_MAP_ENTRIES: Int = 128

    /** Maximum length of a single string value inside a payload. */
    const val MAX_STRING_VALUE_LENGTH: Int = 8 * 1024

    /** Content larger than this must be handed off via URI/file descriptor, never inline. */
    const val INLINE_CONTENT_THRESHOLD_BYTES: Int = 64 * 1024
}
