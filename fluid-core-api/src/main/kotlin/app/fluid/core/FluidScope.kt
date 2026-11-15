package app.fluid.core

/**
 * A capability-scoped permission axis, e.g. `contacts.read`.
 *
 * Scopes belong to capabilities and data classes, never to the AI model. Well-known scopes
 * are declared here; providers may declare additional scopes but services are expected to
 * treat unknown scopes as user-confirmation-required.
 */
@JvmInline
value class FluidScope(val value: String) {
    init {
        require(value.matches(PATTERN)) { "Scope must match lowercase dotted name: $value" }
    }

    override fun toString(): String = value

    companion object {
        private val PATTERN = Regex("""[a-z]+(\.[a-z_]+)+""")
        const val CONTACTS_READ = "contacts.read"
        const val MESSAGES_SEND = "messages.send"
        const val MEDIA_READ = "media.read"
        const val FILES_WRITE = "files.write"
        const val MICROPHONE_CAPTURE = "microphone.capture"
        const val SCREEN_CONTEXT_READ = "screen.context.read"
    }
}

/**
 * Grant state of one scope.
 *
 * [ALLOW_ONCE] and [ALLOW_WHILE_IN_USE] expire automatically; the service, not the client,
 * owns expiry. There is deliberately no "grant to model" state: a model cannot hold grants.
 */
enum class PermissionPolicy {
    /** Operation is rejected. */
    DENIED,

    /** Allowed for a single invocation; the service consumes the grant. */
    ALLOW_ONCE,

    /** Allowed while the calling package is in foreground use; re-checked per invocation. */
    ALLOW_WHILE_IN_USE,

    /** Persistent grant, valid until the user or system revokes it. */
    ALLOW_PERSISTENT,
}
