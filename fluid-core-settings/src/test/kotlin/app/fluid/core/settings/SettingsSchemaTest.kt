package app.fluid.core.settings

import app.fluid.core.ContractVersion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSchemaTest {

    @Test
    fun `current schema has unique typed keys`() {
        val schema = SettingsSchema.current()
        assertTrue(schema.keys.isNotEmpty())
        assertEquals(schema.keys.size, schema.keys.distinctBy { it.name }.size)
        assertEquals(ContractVersion(1, 0), schema.version)
    }

    @Test
    fun `find returns key spec`() {
        val schema = SettingsSchema.current()
        assertEquals("system", schema.find("theme.mode")?.defaultValue)
        assertNull(schema.find("nonexistent.key"))
    }

    @Test
    fun `duplicate keys are rejected`() {
        try {
            SettingsSchema(
                version = ContractVersion(1, 0),
                keys = listOf(
                    SettingsSchema.KeySpec("a.b", SettingsSchema.KeyType.STRING, "x"),
                    SettingsSchema.KeySpec("a.b", SettingsSchema.KeyType.BOOLEAN, "true"),
                ),
            )
            throw AssertionError("expected rejection")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message!!.contains("Duplicate"))
        }
    }

    @Test
    fun `migration preserves unknown keys for downgrade safety`() {
        val stored = StoredSettings(
            schemaVersion = ContractVersion(1, 0),
            values = mapOf("theme.mode" to "dark", "future.key" to "future-value"),
        )
        val migrated = SettingsMigrations.migrate(stored)
        assertEquals("dark", migrated.values["theme.mode"])
        assertEquals("future-value", migrated.values["future.key"])
        // Defaults applied for missing known keys.
        assertEquals("false", migrated.values["motion.reduced"])
        assertEquals(ContractVersion(1, 0), migrated.schemaVersion)
    }

    @Test
    fun `migration fills defaults for missing keys`() {
        val migrated = SettingsMigrations.migrate(StoredSettings(ContractVersion(1, 0), emptyMap()))
        assertEquals("system", migrated.values["theme.mode"])
        assertEquals("disabled", migrated.values["privacy.model.state"])
    }

    @Test
    fun `migration never drops user values`() {
        val userValues = mapOf(
            "theme.mode" to "light",
            "motion.reduced" to "true",
            "identity.device.name" to "My Phone",
        )
        val migrated = SettingsMigrations.migrate(StoredSettings(ContractVersion(1, 0), userValues))
        userValues.forEach { (key, value) -> assertEquals(value, migrated.values[key]) }
    }
}
