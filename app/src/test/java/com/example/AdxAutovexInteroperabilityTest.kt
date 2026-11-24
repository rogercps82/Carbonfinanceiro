package com.example

import com.example.integration.adx.AdxAuthenticityStatus
import com.example.integration.adx.AdxCanonicalJson
import com.example.integration.adx.AdxCryptoSecurity
import com.example.integration.adx.AdxIntegrityV1
import com.example.integration.adx.AdxJsonValue
import com.example.integration.adx.AdxLinkV1
import com.example.integration.adx.AdxManifestV1
import com.example.integration.adx.AdxPackageReader
import com.example.integration.adx.AdxProtocolConstants
import com.example.integration.adx.AdxSyncType
import com.example.integration.adx.InMemoryAdxKeyTrustStore
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Exhaustive regression and interoperability test suite for VexFin ADX 1.0 Receiver
 * testing real AUTOVEX 2.0 FULL package files.
 *
 * Covers:
 * - Item A: Relationships (916 valid links, zero nulls, verb preservation, legacy backward-compat)
 * - Item B: Integrity (ADX_ROOT_V1 framing, root_algorithm recognition, framed root digest, rejection on alteration)
 * - Item C: Authenticity & ECDSA P-256 signature (AUTOVEX public key, nested/legacy format, untrusted/invalid rejection)
 * - Item D: Manifest (12 entities, 916 link counts, active UUIDs partitioned without confusing trip vs toll reimb, conflict rejection)
 * - Item E: Real structural interoperability (0 errors on real AUTOVEX files)
 */
class AdxAutovexInteroperabilityTest {

    private val autovexPublicKeySpkiBase64 =
        "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAEvw/iehyxB9hG3j6u5rOyr03RqYpxGeKms6iFMDVon2UpCY4cf1YqaNM8uWWoqungAhjHgNYMsd54WDI6Ifg9nA=="
    private val autovexSignerKeyId = "autovex-d9b85796bd7db2cd"
    private val autovexExpectedFingerprint =
        "d9b85796bd7db2cdc4802617d23800e45696cd973e81919fc9caf17d64e9a8fa"
    private val autovexExpectedRootDigest =
        "07dcc6f39a16e2b76330f0ecdb183900229a9bff6a3cb330a6598ed16a49d5dd"

    private fun loadResourceBytes(resourcePath: String): ByteArray {
        val stream = javaClass.classLoader?.getResourceAsStream(resourcePath)
            ?: Thread.currentThread().contextClassLoader?.getResourceAsStream(resourcePath)
            ?: javaClass.getResourceAsStream("/$resourcePath")
        if (stream != null) {
            return stream.use { it.readBytes() }
        }
        val fileCandidates = listOf(
            File("src/test/resources", resourcePath),
            File("app/src/test/resources", resourcePath),
            File(resourcePath)
        )
        for (f in fileCandidates) {
            if (f.exists() && f.isFile) {
                return f.readBytes()
            }
        }
        throw IllegalArgumentException("Resource not found: $resourcePath")
    }

    // =========================================================================
    // ITEM A: RELACIONAMENTOS (relationships/links.json)
    // =========================================================================

    @Test
    fun testItemA_ParseRealAutovexLinks_916ValidLinksZeroNulls() {
        val linksBytes = loadResourceBytes("adx_autovex_full/relationships/links.json")
        val errors = mutableListOf<String>()

        val links = AdxPackageReader.parseLinks(linksBytes, errors)

        assertTrue("Zero errors expected when parsing real links.json, got: $errors", errors.isEmpty())
        assertEquals("Must parse exactly 916 links from AUTOVEX package", 916, links.size)

        // Validate zero null/blank UUIDs and strict lowercase RFC 4122 compliance
        links.forEachIndexed { index, link ->
            assertTrue("Link #$index linkUuid must be non-blank", link.linkUuid.isNotBlank())
            assertTrue("Link #$index sourceSyncUuid must be non-blank", link.sourceSyncUuid.isNotBlank())
            assertTrue("Link #$index targetSyncUuid must be non-blank", link.targetSyncUuid.isNotBlank())
            assertTrue("Link #$index sourceSyncUuid RFC 4122", AdxCanonicalJson.isValidSyncUuid(link.sourceSyncUuid))
            assertTrue("Link #$index targetSyncUuid RFC 4122", AdxCanonicalJson.isValidSyncUuid(link.targetSyncUuid))
            assertTrue("Link #$index relationType must be non-blank", link.relationType.isNotBlank())
        }

        // Validate verbs in AUTOVEX real file are captured
        val verbs = links.map { it.relationType.lowercase() }.toSet()
        val expectedAutovexVerbs = setOf(
            "associated_with_trip",
            "audits_toll_entry",
            "belongs_to_batch",
            "belongs_to_vehicle",
            "derived_from_trip",
            "fulfills_plan",
            "imported_in_batch",
            "km_reimbursement_revenue",
            "mirrors_maintenance",
            "uses_km_rate_config"
        )
        expectedAutovexVerbs.forEach { verb ->
            assertTrue("Verb '$verb' must be present in parsed links", verbs.contains(verb))
        }
    }

    @Test
    fun testItemA_LegacyLinkPropertyNamesAndFinancialVerbsCompatibility() {
        // Construct legacy links payload using old property names (sourceEntityType, sourceSyncUuid, etc.)
        // and checking all mandatory financial verbs:
        // belongs_to_vehicle, mirrors_fuel, mirrors_maintenance, mirrors_toll, aggregates_toll, reimburses_trip, reimburses_toll, covers_period
        val u1 = "11111111-1111-4111-8111-111111111101"
        val u2 = "11111111-1111-4111-8111-111111111102"
        val u3 = "11111111-1111-4111-8111-111111111103"
        val u4 = "11111111-1111-4111-8111-111111111104"
        val u5 = "11111111-1111-4111-8111-111111111105"
        val u6 = "11111111-1111-4111-8111-111111111106"
        val u7 = "11111111-1111-4111-8111-111111111107"
        val u8 = "11111111-1111-4111-8111-111111111108"
        val u9 = "11111111-1111-4111-8111-111111111109"

        val legacyJson = """
            [
              {"linkUuid":"$u1","sourceEntityType":"fuel_entries","sourceSyncUuid":"$u1","targetEntityType":"vehicles","targetSyncUuid":"$u2","relationType":"belongs_to_vehicle"},
              {"linkUuid":"$u2","sourceEntityType":"financial_entries","sourceSyncUuid":"$u2","targetEntityType":"fuel_entries","targetSyncUuid":"$u1","relationType":"mirrors_fuel"},
              {"linkUuid":"$u3","sourceEntityType":"financial_entries","sourceSyncUuid":"$u3","targetEntityType":"maintenance_entries","targetSyncUuid":"$u4","relationType":"mirrors_maintenance"},
              {"linkUuid":"$u4","sourceEntityType":"financial_entries","sourceSyncUuid":"$u4","targetEntityType":"toll_entries","targetSyncUuid":"$u5","relationType":"mirrors_toll"},
              {"linkUuid":"$u5","sourceEntityType":"financial_entries","sourceSyncUuid":"$u5","targetEntityType":"toll_import_batches","targetSyncUuid":"$u6","relationType":"aggregates_toll"},
              {"linkUuid":"$u6","sourceEntityType":"revenue_entries","sourceSyncUuid":"$u6","targetEntityType":"trip_entries","targetSyncUuid":"$u7","relationType":"reimburses_trip"},
              {"linkUuid":"$u7","sourceEntityType":"revenue_entries","sourceSyncUuid":"$u7","targetEntityType":"toll_reimbursement_history","targetSyncUuid":"$u8","relationType":"reimburses_toll"},
              {"linkUuid":"$u8","sourceEntityType":"financial_entries","sourceSyncUuid":"$u8","targetEntityType":"financial_periods","targetSyncUuid":"$u9","relationType":"covers_period"}
            ]
        """.trimIndent()

        val errors = mutableListOf<String>()
        val parsed = AdxPackageReader.parseLinks(legacyJson.toByteArray(StandardCharsets.UTF_8), errors)

        assertTrue("Zero errors expected on legacy links: $errors", errors.isEmpty())
        assertEquals(8, parsed.size)

        val verbSet = parsed.map { it.relationType }.toSet()
        assertTrue(verbSet.contains("BELONGS_TO_VEHICLE"))
        assertTrue(verbSet.contains("MIRRORS_FUEL"))
        assertTrue(verbSet.contains("MIRRORS_MAINTENANCE"))
        assertTrue(verbSet.contains("MIRRORS_TOLL"))
        assertTrue(verbSet.contains("AGGREGATES_TOLL"))
        assertTrue(verbSet.contains("REIMBURSES_TRIP"))
        assertTrue(verbSet.contains("REIMBURSES_TOLL"))
        assertTrue(verbSet.contains("COVERS_PERIOD"))
    }

    // =========================================================================
    // ITEM B: INTEGRIDADE (integrity.json)
    // =========================================================================

    @Test
    fun testItemB_ParseRealAutovexIntegrity_FramingAndRootDigest() {
        val integrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val errors = mutableListOf<String>()

        val integrity = AdxPackageReader.parseIntegrity(integrityBytes, errors)

        assertTrue("Zero errors expected on real integrity.json: $errors", errors.isEmpty())
        assertEquals("ADX_ROOT_V1", integrity.framing)
        assertEquals("SHA-256", integrity.hashAlgorithm)
        assertEquals(autovexExpectedRootDigest, integrity.rootDigest)
        assertEquals(16, integrity.fileDigests.size)
        assertEquals(autovexSignerKeyId, integrity.signerKeyId)
        assertEquals(autovexExpectedFingerprint, integrity.signerFingerprintSha256)
        assertEquals(autovexPublicKeySpkiBase64, integrity.signerPublicKeySpkiBase64)

        // Verify computed framed root digest matches real AUTOVEX root digest
        val computedRoot = AdxCryptoSecurity.computeFramedRootDigest(integrity.fileDigests)
        assertEquals("Computed framed root digest must match integrity.rootDigest exactly", autovexExpectedRootDigest, computedRoot)
    }

    @Test
    fun testItemB_IntegrityRejectionWhenDigestAltered() {
        val integrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val errors = mutableListOf<String>()
        val integrity = AdxPackageReader.parseIntegrity(integrityBytes, errors)
        assertTrue(errors.isEmpty())

        // Corrupt one file digest
        val alteredDigests = integrity.fileDigests.toMutableMap()
        alteredDigests["manifest.json"] = "ffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffffff"

        val recomputedRoot = AdxCryptoSecurity.computeFramedRootDigest(alteredDigests)
        assertFalse("Altered file digest must change the computed root digest", recomputedRoot == integrity.rootDigest)
    }

    // =========================================================================
    // ITEM C: AUTENTICIDADE E ASSINATURA ECDSA P-256
    // =========================================================================

    @Test
    fun testItemC_AutovexSignatureVerificationWithTrustedKey() {
        val manifestBytes = loadResourceBytes("adx_autovex_full/manifest.json")
        val integrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val errors = mutableListOf<String>()

        val manifest = AdxPackageReader.parseManifest(manifestBytes, errors)
        val integrity = AdxPackageReader.parseIntegrity(integrityBytes, errors)
        assertTrue("Parsing errors must be empty: $errors", errors.isEmpty())

        // 1. Derive and assert public key fingerprint
        val pubKey = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(autovexPublicKeySpkiBase64)
        val fullFp = AdxCryptoSecurity.fullPublicKeyFingerprintSha256(pubKey).lowercase()
        assertEquals(autovexExpectedFingerprint, fullFp)

        // 2. Register key in trust store
        val trustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender("AUTOVEX_2_0", pubKey)
        }

        // 3. Verify authenticity
        val status = AdxPackageReader.verifyAuthenticity(manifest, integrity, trustStore)
        assertEquals("Autenticidade deve ser VERIFIED com a chave pareada do AUTOVEX", AdxAuthenticityStatus.VERIFIED, status)
    }

    @Test
    fun testItemC_NestedAndLegacySignatureFormatCompatibility() {
        val manifestBytes = loadResourceBytes("adx_autovex_full/manifest.json")
        val errors = mutableListOf<String>()
        val manifest = AdxPackageReader.parseManifest(manifestBytes, errors)
        assertTrue(errors.isEmpty())

        val pubKey = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(autovexPublicKeySpkiBase64)
        val trustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender("AUTOVEX_2_0", pubKey)
        }

        // Nested format (from real AUTOVEX integrity.json)
        val realIntegrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val nestedIntegrity = AdxPackageReader.parseIntegrity(realIntegrityBytes, errors)
        assertEquals(AdxAuthenticityStatus.VERIFIED, AdxPackageReader.verifyAuthenticity(manifest, nestedIntegrity, trustStore))

        // Legacy format (signature_base64 and signer_key_id at root level)
        val legacyIntegrityJson = """
            {
              "framing": "ADX_ROOT_V1",
              "hash_algorithm": "SHA-256",
              "root_digest": "$autovexExpectedRootDigest",
              "signature_algorithm": "ECDSA_P256_SHA256",
              "signature_base64": "${nestedIntegrity.signatureBase64}",
              "signer_key_id": "$autovexSignerKeyId",
              "signer_fingerprint_sha256": "$autovexExpectedFingerprint",
              "files": {}
            }
        """.trimIndent()
        val legacyIntegrity = AdxPackageReader.parseIntegrity(legacyIntegrityJson.toByteArray(StandardCharsets.UTF_8), errors)
        assertEquals(AdxAuthenticityStatus.VERIFIED, AdxPackageReader.verifyAuthenticity(manifest, legacyIntegrity, trustStore))
    }

    @Test
    fun testItemC_RejectionWhenSignatureAlteredOrKeyUntrusted() {
        val manifestBytes = loadResourceBytes("adx_autovex_full/manifest.json")
        val integrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val errors = mutableListOf<String>()
        val manifest = AdxPackageReader.parseManifest(manifestBytes, errors)
        val integrity = AdxPackageReader.parseIntegrity(integrityBytes, errors)

        val pubKey = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(autovexPublicKeySpkiBase64)
        val trustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender("AUTOVEX_2_0", pubKey)
        }

        // 1. Corrupted signature -> INVALID_SIGNATURE
        val corruptedSig = integrity.signatureBase64.dropLast(4) + "AAAA"
        val corruptedIntegrity = integrity.copy(signatureBase64 = corruptedSig)
        val statusInvalid = AdxPackageReader.verifyAuthenticity(manifest, corruptedIntegrity, trustStore)
        assertEquals(AdxAuthenticityStatus.INVALID_SIGNATURE, statusInvalid)

        // 2. Untrusted key (empty trust store) -> UNTRUSTED_KEY
        val emptyTrustStore = InMemoryAdxKeyTrustStore()
        val statusUntrusted = AdxPackageReader.verifyAuthenticity(manifest, integrity, emptyTrustStore)
        assertEquals(AdxAuthenticityStatus.UNTRUSTED_KEY, statusUntrusted)

        // 3. Different key in trust store -> UNTRUSTED_KEY
        val differentPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val differentTrustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender("AUTOVEX_2_0", differentPair.public)
        }
        val statusMismatchedKey = AdxPackageReader.verifyAuthenticity(manifest, integrity, differentTrustStore)
        assertEquals(AdxAuthenticityStatus.UNTRUSTED_KEY, statusMismatchedKey)
    }

    // =========================================================================
    // ITEM D: MANIFESTO (manifest.json)
    // =========================================================================

    @Test
    fun testItemD_ParseRealAutovexManifest_All12EntitiesAndLinkCounts() {
        val manifestBytes = loadResourceBytes("adx_autovex_full/manifest.json")
        val errors = mutableListOf<String>()

        val manifest = AdxPackageReader.parseManifest(manifestBytes, errors)

        assertTrue("Zero errors expected on real manifest.json: $errors", errors.isEmpty())
        assertEquals("1.0", manifest.protocolVersion)
        assertEquals("b7a89368-c23c-47db-938f-a27deccb0499", manifest.packageId)
        assertEquals("AUTOVEX_2_0", manifest.sourceApp)
        assertEquals("VEXFIN", manifest.destinationApp)
        assertEquals(AdxSyncType.FULL, manifest.syncType)

        // Confirm 916 links reported in entityCounts / counts
        assertEquals("Manifest entityCounts must contain 916 links", 916, manifest.entityCounts["links"])

        // All 12 FINANCIAL_CORE entities must be present
        val expectedEntities = setOf(
            "vehicles",
            "km_rate_configs",
            "maintenance_plans",
            "fuel_entries",
            "maintenance_entries",
            "toll_entries",
            "toll_import_batches",
            "toll_reimbursement_history",
            "trip_entries",
            "revenue_entries",
            "revenue_payments",
            "financial_entries"
        )
        expectedEntities.forEach { entity ->
            assertTrue("Entity '$entity' must be recognized in activeUuidsByEntity", manifest.activeUuidsByEntity.containsKey(entity))
        }

        // Active UUIDs correctly partitioned: trip_entries (13) vs toll_reimbursement_history (155)
        val tripUuids = manifest.activeUuidsByEntity["trip_entries"]
        assertNotNull("trip_entries must exist in activeUuidsByEntity", tripUuids)
        assertEquals(13, tripUuids!!.size)

        val tollReimbUuids = manifest.activeUuidsByEntity["toll_reimbursement_history"]
        assertNotNull("toll_reimbursement_history must exist in activeUuidsByEntity", tollReimbUuids)
        assertEquals(155, tollReimbUuids!!.size)

        // Ensure disjoint sets so trip_entries and toll_reimbursement_history are never confused
        val intersection = tripUuids.intersect(tollReimbUuids)
        assertTrue("trip_entries and toll_reimbursement_history UUIDs must be completely disjoint", intersection.isEmpty())

        // Flattened activeUuids contains all items
        assertTrue(manifest.activeUuids.containsAll(tripUuids))
        assertTrue(manifest.activeUuids.containsAll(tollReimbUuids))
    }

    @Test
    fun testItemD_ManifestWith1466ActiveUuidsPartitionedAcrossEntities() {
        // Build a synthetic manifest with 1,466 active UUIDs partitioned across entities
        val trips = (1..500).map { UUID.randomUUID().toString().lowercase() }
        val tollReimbs = (1..500).map { UUID.randomUUID().toString().lowercase() }
        val tolls = (1..466).map { UUID.randomUUID().toString().lowercase() }
        val totalExpected = trips.size + tollReimbs.size + tolls.size
        assertEquals(1466, totalExpected)

        fun listToJson(list: List<String>) = list.joinToString(",", "[", "]") { "\"$it\"" }

        val syntheticJson = """
            {
              "protocol_version": "1.0",
              "package_id": "${UUID.randomUUID().toString().lowercase()}",
              "source_app": "AUTOVEX_2_0",
              "destination_app": "VEXFIN",
              "profile": "${AdxProtocolConstants.PROFILE_FINANCIAL_CORE}",
              "sync_type": "FULL",
              "entity_counts": {
                "trip_entries": 500,
                "toll_reimbursement_history": 500,
                "toll_entries": 466,
                "links": 916
              },
              "active_uuids": {
                "trip_entries": ${listToJson(trips)},
                "toll_reimbursement_history": ${listToJson(tollReimbs)},
                "toll_entries": ${listToJson(tolls)}
              }
            }
        """.trimIndent()

        val errors = mutableListOf<String>()
        val manifest = AdxPackageReader.parseManifest(syntheticJson.toByteArray(StandardCharsets.UTF_8), errors)

        assertTrue("Zero errors expected: $errors", errors.isEmpty())
        assertEquals(1466, manifest.activeUuids.size)
        assertEquals(500, manifest.activeUuidsByEntity["trip_entries"]?.size)
        assertEquals(500, manifest.activeUuidsByEntity["toll_reimbursement_history"]?.size)
        assertEquals(466, manifest.activeUuidsByEntity["toll_entries"]?.size)

        // Confirm flattening without confusion
        assertTrue(manifest.activeUuids.containsAll(trips))
        assertTrue(manifest.activeUuids.containsAll(tollReimbs))
        assertTrue(manifest.activeUuids.containsAll(tolls))
    }

    @Test
    fun testItemD_ManifestRejectionOnConflictingDuplicateKeys() {
        // 1. Conflicting source_app
        val jsonConflictingSource = """
            {
              "protocol_version": "1.0",
              "package_id": "${UUID.randomUUID()}",
              "source_app": "AUTOVEX_2_0",
              "sourceApp": "OTHER_APP",
              "destination_app": "VEXFIN",
              "profile": "${AdxProtocolConstants.PROFILE_FINANCIAL_CORE}",
              "sync_type": "FULL"
            }
        """.trimIndent()
        val err1 = mutableListOf<String>()
        AdxPackageReader.parseManifest(jsonConflictingSource.toByteArray(StandardCharsets.UTF_8), err1)
        assertTrue(err1.any { it.contains("conflitantes de 'source_app'") })

        // 2. Conflicting protocol_version
        val jsonConflictingVersion = """
            {
              "protocol_version": "1.0",
              "protocolVersion": "2.0",
              "package_id": "${UUID.randomUUID()}",
              "source_app": "AUTOVEX_2_0",
              "destination_app": "VEXFIN",
              "profile": "${AdxProtocolConstants.PROFILE_FINANCIAL_CORE}",
              "sync_type": "FULL"
            }
        """.trimIndent()
        val err2 = mutableListOf<String>()
        AdxPackageReader.parseManifest(jsonConflictingVersion.toByteArray(StandardCharsets.UTF_8), err2)
        assertTrue(err2.any { it.contains("conflitantes de 'protocol_version'") })

        // 3. Conflicting sync_type
        val jsonConflictingSyncType = """
            {
              "protocol_version": "1.0",
              "package_id": "${UUID.randomUUID()}",
              "source_app": "AUTOVEX_2_0",
              "destination_app": "VEXFIN",
              "profile": "${AdxProtocolConstants.PROFILE_FINANCIAL_CORE}",
              "sync_type": "FULL",
              "syncType": "INCREMENTAL"
            }
        """.trimIndent()
        val err3 = mutableListOf<String>()
        AdxPackageReader.parseManifest(jsonConflictingSyncType.toByteArray(StandardCharsets.UTF_8), err3)
        assertTrue(err3.any { it.contains("conflitantes de 'sync_type'") })
    }

    // =========================================================================
    // ITEM E: TESTE DE INTEROPERABILIDADE REAL (4 ARQUIVOS ORIGINAIS AUTOVEX)
    // =========================================================================

    @Test
    fun testItemE_RealAutovexStructuralFilesValidationZeroErrors() {
        val manifestBytes = loadResourceBytes("adx_autovex_full/manifest.json")
        val integrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val linksBytes = loadResourceBytes("adx_autovex_full/relationships/links.json")
        val indexBytes = loadResourceBytes("adx_autovex_full/attachments/index.json")

        val pubKey = AdxCryptoSecurity.decodePublicKeyFromBase64OrPem(autovexPublicKeySpkiBase64)
        val trustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender("AUTOVEX_2_0", pubKey)
        }

        val errors = AdxPackageReader.validateStructuralFiles(
            manifestBytes = manifestBytes,
            integrityBytes = integrityBytes,
            linksBytes = linksBytes,
            attachmentsIndexBytes = indexBytes,
            trustStore = trustStore
        )

        assertTrue(
            "Submissão dos 4 arquivos reais do pacote AUTOVEX deve produzir ZERO erros estruturais, mas obteve: $errors",
            errors.isEmpty()
        )
    }

    @Test
    fun testItemE_PackageParsingWithRealStructuralFiles() {
        val manifestBytes = loadResourceBytes("adx_autovex_full/manifest.json")
        val integrityBytes = loadResourceBytes("adx_autovex_full/integrity.json")
        val linksBytes = loadResourceBytes("adx_autovex_full/relationships/links.json")
        val indexBytes = loadResourceBytes("adx_autovex_full/attachments/index.json")

        // Parse integrity to obtain the expected 16 file list and hashes
        val parseErrors = mutableListOf<String>()
        val integrity = AdxPackageReader.parseIntegrity(integrityBytes, parseErrors)
        assertTrue(parseErrors.isEmpty())

        // Build a complete in-memory zip archive that includes the 4 real files
        val testPair = AdxCryptoSecurity.generateEphemeralP256KeyPair()
        val testKeyId = "autovex-${AdxCryptoSecurity.publicKeyFingerprint(testPair.public)}"

        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            // 1. manifest.json
            zos.putNextEntry(ZipEntry("manifest.json"))
            zos.write(manifestBytes)
            zos.closeEntry()

            // 2. relationships/links.json
            zos.putNextEntry(ZipEntry("relationships/links.json"))
            zos.write(linksBytes)
            zos.closeEntry()

            // 3. attachments/index.json
            zos.putNextEntry(ZipEntry("attachments/index.json"))
            zos.write(indexBytes)
            zos.closeEntry()

            // 4. deletions/tombstones.json (empty list matching its sha256 or parsed correctly)
            zos.putNextEntry(ZipEntry("deletions/tombstones.json"))
            zos.write("[]".toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()

            // 5. entities/*.json (one file for each entity declared in counts)
            val entityTypes = listOf(
                "vehicles", "km_rate_configs", "maintenance_plans", "fuel_entries",
                "maintenance_entries", "toll_entries", "toll_import_batches",
                "toll_reimbursement_history", "trip_entries", "revenue_entries",
                "revenue_payments", "financial_entries"
            )
            for (entity in entityTypes) {
                zos.putNextEntry(ZipEntry("entities/$entity.json"))
                zos.write("[]".toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }

            // Create matching integrity.json for this test package
            val fileDigests = linkedMapOf<String, String>()
            fileDigests["manifest.json"] = AdxCryptoSecurity.sha256Hex(manifestBytes)
            fileDigests["relationships/links.json"] = AdxCryptoSecurity.sha256Hex(linksBytes)
            fileDigests["attachments/index.json"] = AdxCryptoSecurity.sha256Hex(indexBytes)
            fileDigests["deletions/tombstones.json"] = AdxCryptoSecurity.sha256Hex("[]".toByteArray(StandardCharsets.UTF_8))
            for (entity in entityTypes) {
                fileDigests["entities/$entity.json"] = AdxCryptoSecurity.sha256Hex("[]".toByteArray(StandardCharsets.UTF_8))
            }

            val rootDigest = AdxCryptoSecurity.computeFramedRootDigest(fileDigests)
            val manifest = AdxPackageReader.parseManifest(manifestBytes, mutableListOf())
            val sigPayload = AdxPackageReader.buildSignaturePayload(manifest, rootDigest)

            // Sign using an ephemeral test key for this synthetic package
            val sigB64 = Base64.getEncoder().encodeToString(AdxCryptoSecurity.signBytes(testPair.private, sigPayload))

            val syntheticIntegrityJson = """
                {
                  "root_algorithm": "ADX_ROOT_V1",
                  "digest_algorithm": "SHA-256",
                  "root_digest": "$rootDigest",
                  "signature": {
                    "algorithm": "ECDSA_P256_SHA256",
                    "signature_base64": "$sigB64",
                    "signer_key_id": "$testKeyId",
                    "signer_fingerprint_sha256": "${AdxCryptoSecurity.fullPublicKeyFingerprintSha256(testPair.public)}"
                  },
                  "files": {
                    ${fileDigests.entries.joinToString(",\n") { "\"${it.key}\": \"${it.value}\"" }}
                  }
                }
            """.trimIndent()

            zos.putNextEntry(ZipEntry("integrity.json"))
            zos.write(syntheticIntegrityJson.toByteArray(StandardCharsets.UTF_8))
            zos.closeEntry()
        }

        val testTrustStore = InMemoryAdxKeyTrustStore().apply {
            trustSender("AUTOVEX_2_0", testPair.public)
        }

        val outcome = AdxPackageReader.readAndValidateBytes(baos.toByteArray(), testTrustStore)
        assertTrue("Package read must succeed as Parsed, got: $outcome", outcome is AdxPackageReader.ReadOutcome.Parsed)
        val parsed = (outcome as AdxPackageReader.ReadOutcome.Parsed).pkg

        assertTrue("All file hashes and ADX_ROOT_V1 root digest must match", parsed.sha256Valid)
        assertEquals("Authenticity must be VERIFIED", AdxAuthenticityStatus.VERIFIED, parsed.authenticityStatus)
        assertEquals("Must parse exactly 916 links from real AUTOVEX links.json", 916, parsed.links.size)
        assertEquals("Package ID must match real manifest", "b7a89368-c23c-47db-938f-a27deccb0499", parsed.manifest.packageId)
        assertTrue("Zero structural errors expected", parsed.structuralErrors.isEmpty())
    }
}
