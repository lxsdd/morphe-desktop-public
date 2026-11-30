/*
 * Copyright 2026 Morphe.
 * https://github.com/MorpheApp/morphe-desktop
 */
package app.morphe.engine.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class EngineConfigKeystorePasswordTest {
    @Test
    fun `explicitly empty entry password survives the signing configuration`() {
        val details = assertNotNull(
            EngineConfig(
                keystorePath = "synthetic-keystore.p12",
                keystoreEntryPassword = "",
            ).toKeyStoreDetails()
        )
        assertEquals("", details.password)
    }

    @Test
    fun `omitted entry password retains the existing legacy default`() {
        val config = EngineConfig(keystorePath = "synthetic-keystore.p12")
        val details = assertNotNull(config.toKeyStoreDetails())
        assertEquals(config.keystoreEntryPassword, details.password)
    }

    @Test
    fun `explicit nonempty entry password is unchanged`() {
        val details = assertNotNull(
            EngineConfig(
                keystorePath = "synthetic-keystore.p12",
                keystoreEntryPassword = "synthetic-example-pass",
            ).toKeyStoreDetails()
        )
        assertEquals("synthetic-example-pass", details.password)
    }

    @Test
    fun `no configured custom keystore does not create signing details`() {
        assertNull(EngineConfig(keystoreEntryPassword = "").toKeyStoreDetails())
    }
}
