package com.example

import com.example.integration.adx.AdxPackageReader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.charset.StandardCharsets

class AdxTombstoneAutovexCompatibilityTest {

    private val validUuid = "7bb02108-2df1-42bf-8d34-58e23d541ffc"

    @Test
    fun parsesAutovexEntitySyncUuidAndDeletedAtFields() {
        val json = """
            {
              "tombstoneCount": 1,
              "tombstones": [{
                "changeId": "change-001",
                "changeSequence": 42,
                "deletedAt": 1770000000000,
                "entitySyncUuid": "$validUuid",
                "entityType": "fuel_entries",
                "itemDigestSha256": "0123456789abcdef",
                "parentEntityType": null,
                "parentSyncUuid": null,
                "cascadeDepth": 0
              }]
            }
        """.trimIndent().toByteArray(StandardCharsets.UTF_8)
        val errors = mutableListOf<String>()

        val tombstones = AdxPackageReader.parseTombstones(json, errors)

        assertTrue("AUTOVEX tombstone must parse without validation errors: $errors", errors.isEmpty())
        assertEquals(1, tombstones.size)
        assertEquals(validUuid, tombstones.single().syncUuid)
        assertEquals("fuel_entries", tombstones.single().entityType)
        assertEquals(42L, tombstones.single().changeSequence)
        assertEquals(1770000000000L, tombstones.single().deletedAtMillis)
    }

    @Test
    fun acceptsSnakeCaseEntitySyncUuidAlias() {
        val json = """[{"entity_sync_uuid":"$validUuid","entity_type":"fuel_entries"}]"""
            .toByteArray(StandardCharsets.UTF_8)
        val errors = mutableListOf<String>()

        val tombstones = AdxPackageReader.parseTombstones(json, errors)

        assertTrue(errors.isEmpty())
        assertEquals(validUuid, tombstones.single().syncUuid)
    }

    @Test
    fun stillRejectsMissingOrInvalidTombstoneUuid() {
        val json = """[{"entityType":"fuel_entries","entitySyncUuid":null}]"""
            .toByteArray(StandardCharsets.UTF_8)
        val errors = mutableListOf<String>()

        val tombstones = AdxPackageReader.parseTombstones(json, errors)

        assertTrue(tombstones.isEmpty())
        assertTrue(errors.any { it.contains("syncUuid inválido") })
    }
}
