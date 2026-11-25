package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface AdxReceiverDao {

    // Package History (Replay protection & baseline tracking)
    @Query("SELECT * FROM adx_package_history ORDER BY processedAtMillis DESC LIMIT 50")
    fun observePackageHistory(): Flow<List<AdxPackageHistoryEntity>>

    @Query("SELECT * FROM adx_package_history WHERE packageId = :packageId LIMIT 1")
    suspend fun findPackageById(packageId: String): AdxPackageHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertPackageHistory(entry: AdxPackageHistoryEntity)

    // Entity Mappings (syncUuid -> local VexFin records + digest/version/tombstone tracking)
    @Query("SELECT * FROM adx_entity_mappings")
    suspend fun getAllMappingsOnce(): List<AdxEntityMappingEntity>

    @Query("SELECT * FROM adx_entity_mappings WHERE syncUuid = :syncUuid LIMIT 1")
    suspend fun findMappingBySyncUuid(syncUuid: String): AdxEntityMappingEntity?

    @Query("SELECT * FROM adx_entity_mappings WHERE lastChangeId = :changeId LIMIT 1")
    suspend fun findMappingByChangeId(changeId: String): AdxEntityMappingEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertMapping(mapping: AdxEntityMappingEntity)

    // Conflicts
    @Query("SELECT * FROM adx_conflicts ORDER BY createdAtMillis DESC LIMIT 100")
    fun observeConflicts(): Flow<List<AdxConflictEntity>>

    @Query("SELECT * FROM adx_conflicts WHERE packageId = :packageId")
    suspend fun getConflictsForPackage(packageId: String): List<AdxConflictEntity>

    @Query("SELECT * FROM adx_conflicts WHERE syncUuid = :syncUuid AND resolutionStatus != 'RESOLVED'")
    suspend fun getUnresolvedConflictsForSyncUuid(syncUuid: String): List<AdxConflictEntity>

    @Query("SELECT * FROM adx_conflicts WHERE resolutionStatus != 'RESOLVED' ORDER BY createdAtMillis DESC")
    suspend fun getAllUnresolvedConflictsOnce(): List<AdxConflictEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertConflict(conflict: AdxConflictEntity)

    // Emitted Signed Receipts
    @Query("SELECT * FROM adx_receipt_history ORDER BY createdAtMillis DESC LIMIT 50")
    fun observeReceipts(): Flow<List<AdxReceiptHistoryEntity>>

    @Query("SELECT * FROM adx_receipt_history WHERE packageId = :packageId ORDER BY createdAtMillis DESC LIMIT 1")
    suspend fun findLatestReceiptForPackage(packageId: String): AdxReceiptHistoryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertReceipt(receipt: AdxReceiptHistoryEntity)

    // Attachments
    @Query("SELECT * FROM adx_attachments ORDER BY importedAtMillis DESC")
    fun observeAttachments(): Flow<List<AdxAttachmentEntity>>

    @Query("SELECT * FROM adx_attachments WHERE relatedSyncUuid = :syncUuid")
    suspend fun getAttachmentsForEntity(syncUuid: String): List<AdxAttachmentEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAttachment(attachment: AdxAttachmentEntity)
}
