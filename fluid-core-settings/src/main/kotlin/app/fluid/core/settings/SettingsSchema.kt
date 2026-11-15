package app.fluid.core.settings

import app.fluid.core.ContractVersion

/**
 * Shared settings schema owned by Core (CORE.md §9).
 *
 * Rules:
 * - application-specific settings stay inside their owning applications;
 * - every key is typed and versioned; unknown keys from newer schemas are preserved verbatim
 *   (never dropped) so a downgrade cannot lose user values;
 * - migrations are pure functions from one schema version to the next, validated by tests;
 * - defaults are rollback-safe: removing a key falls back to the previous default, not to a
 *   crash or a blank.
 */
data class SettingsSchema(
    val version: ContractVersion,
    val keys: List<KeySpec>,
) {
    data class KeySpec(
        val name: String,
        val type: KeyType,
        val defaultValue: String,
        val migratedFrom: String? = null,
    )

    enum class KeyType { STRING, BOOLEAN, INT }

    init {
        require(keys.size <= MAX_KEYS) { "Settings key set exceeds bound" }
        require(keys.distinctBy { it.name }.size == keys.size) { "Duplicate settings key" }
    }

    fun find(name: String): KeySpec? = keys.firstOrNull { it.name == name }

    companion object {
        const val MAX_KEYS = 256

        /** Current schema; bump minor for additions, major for breaking changes. */
        fun current(): SettingsSchema = SettingsSchema(
            version = ContractVersion(1, 0),
            keys = listOf(
                KeySpec("theme.mode", KeyType.STRING, "system"),
                KeySpec("motion.reduced", KeyType.BOOLEAN, "false"),
                KeySpec("privacy.model.state", KeyType.STRING, "disabled"),
                KeySpec("integrations.enabled", KeyType.STRING, ""),
                KeySpec("identity.device.name", KeyType.STRING, "Fluid Device"),
            ),
        )
    }
}

/**
 * Pure migration chain for shared settings. Migrations only add keys, rename keys with value
 * preservation, or change defaults — never delete user values.
 */
object SettingsMigrations {

    private val chain: List<(StoredSettings) -> StoredSettings> = listOf(
        // 1.0 -> 1.1 (example placeholder): no-op while schema is at 1.0.
        { it },
    )

    /** Applies migrations to bring stored settings to the current schema version. */
    fun migrate(stored: StoredSettings, current: SettingsSchema = SettingsSchema.current()): StoredSettings {
        var migrated = stored
        for (step in chain) {
            migrated = step(migrated)
        }
        // Preserve unknown keys from newer schemas (downgrade safety).
        val knownNames = current.keys.map { it.name }.toSet()
        val unknown = migrated.values.filterKeys { it !in knownNames }
        val defaults = current.keys.associate { it.name to it.defaultValue }
            .filterKeys { it !in migrated.values }
        return migrated.copy(
            schemaVersion = current.version,
            values = migrated.values + defaults + unknown,
        )
    }
}

/** Persisted shared settings document. Values are strings typed by [SettingsSchema]. */
data class StoredSettings(
    val schemaVersion: ContractVersion,
    val values: Map<String, String>,
)
