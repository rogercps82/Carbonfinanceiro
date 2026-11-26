package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

/**
 * Dedicated full-fidelity Room DAO for VexFin backup, occupancy inspection,
 * and transactional full-database restore across all 14 Room v3 tables.
 *
 * Design guarantees:
 * - Zero LIMIT clauses and zero status/archive/active/demo filters on SELECTs.
 * - Strict OnConflictStrategy.ABORT on all batch inserts (never REPLACE), ensuring
 *   any PK or UNIQUE constraint violation aborts and rolls back the SQLite transaction.
 * - Independent from existing application DAOs and ADX 1.0 receiver DAOs.
 */
@Dao
interface VexFinBackupDao {

    // -------------------------------------------------------------------------
    // Full-fidelity SELECTs (all 14 Room v3 tables, no LIMIT, no filters)
    // -------------------------------------------------------------------------

    @Query("SELECT * FROM accounts ORDER BY id ASC")
    suspend fun getAllAccounts(): List<AccountEntity>

    @Query("SELECT * FROM categories ORDER BY id ASC")
    suspend fun getAllCategories(): List<CategoryEntity>

    @Query("SELECT * FROM transactions ORDER BY id ASC")
    suspend fun getAllTransactions(): List<TransactionEntity>

    @Query("SELECT * FROM vehicles ORDER BY id ASC")
    suspend fun getAllVehicles(): List<VehicleEntity>

    @Query("SELECT * FROM vehicle_events ORDER BY id ASC")
    suspend fun getAllVehicleEvents(): List<VehicleEventEntity>

    @Query("SELECT * FROM reimbursements ORDER BY id ASC")
    suspend fun getAllReimbursements(): List<ReimbursementEntity>

    @Query("SELECT * FROM financial_periods ORDER BY periodKey ASC")
    suspend fun getAllFinancialPeriods(): List<FinancialPeriodEntity>

    @Query("SELECT * FROM audit_logs ORDER BY id ASC")
    suspend fun getAllAuditLogs(): List<AuditLogEntity>

    @Query("SELECT * FROM adx_import_logs ORDER BY id ASC")
    suspend fun getAllAdxImportLogs(): List<AdxImportLogEntity>

    @Query("SELECT * FROM adx_package_history ORDER BY packageId ASC")
    suspend fun getAllAdxPackageHistory(): List<AdxPackageHistoryEntity>

    @Query("SELECT * FROM adx_entity_mappings ORDER BY syncUuid ASC")
    suspend fun getAllAdxEntityMappings(): List<AdxEntityMappingEntity>

    @Query("SELECT * FROM adx_conflicts ORDER BY id ASC")
    suspend fun getAllAdxConflicts(): List<AdxConflictEntity>

    @Query("SELECT * FROM adx_receipt_history ORDER BY receiptId ASC")
    suspend fun getAllAdxReceiptHistory(): List<AdxReceiptHistoryEntity>

    @Query("SELECT * FROM adx_attachments ORDER BY attachmentId ASC")
    suspend fun getAllAdxAttachments(): List<AdxAttachmentEntity>

    // -------------------------------------------------------------------------
    // Strict batch INSERTs (OnConflictStrategy.ABORT — never silent REPLACE)
    // -------------------------------------------------------------------------

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAccounts(items: List<AccountEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertCategories(items: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertTransactions(items: List<TransactionEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVehicles(items: List<VehicleEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertVehicleEvents(items: List<VehicleEventEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertReimbursements(items: List<ReimbursementEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertFinancialPeriods(items: List<FinancialPeriodEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAuditLogs(items: List<AuditLogEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAdxImportLogs(items: List<AdxImportLogEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAdxPackageHistory(items: List<AdxPackageHistoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAdxEntityMappings(items: List<AdxEntityMappingEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAdxConflicts(items: List<AdxConflictEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAdxReceiptHistory(items: List<AdxReceiptHistoryEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    suspend fun insertAdxAttachments(items: List<AdxAttachmentEntity>)

    // -------------------------------------------------------------------------
    // Full-table DELETEs (executed exclusively inside db.withTransaction)
    // -------------------------------------------------------------------------

    @Query("DELETE FROM adx_attachments")
    suspend fun deleteAllAdxAttachments()

    @Query("DELETE FROM adx_receipt_history")
    suspend fun deleteAllAdxReceiptHistory()

    @Query("DELETE FROM adx_conflicts")
    suspend fun deleteAllAdxConflicts()

    @Query("DELETE FROM adx_entity_mappings")
    suspend fun deleteAllAdxEntityMappings()

    @Query("DELETE FROM adx_package_history")
    suspend fun deleteAllAdxPackageHistory()

    @Query("DELETE FROM adx_import_logs")
    suspend fun deleteAllAdxImportLogs()

    @Query("DELETE FROM audit_logs")
    suspend fun deleteAllAuditLogs()

    @Query("DELETE FROM financial_periods")
    suspend fun deleteAllFinancialPeriods()

    @Query("DELETE FROM reimbursements")
    suspend fun deleteAllReimbursements()

    @Query("DELETE FROM vehicle_events")
    suspend fun deleteAllVehicleEvents()

    @Query("DELETE FROM transactions")
    suspend fun deleteAllTransactions()

    @Query("DELETE FROM vehicles")
    suspend fun deleteAllVehicles()

    @Query("DELETE FROM categories")
    suspend fun deleteAllCategories()

    @Query("DELETE FROM accounts")
    suspend fun deleteAllAccounts()

    // -------------------------------------------------------------------------
    // Occupancy & Pre-Commit Integrity Count Queries (unfiltered, no LIMIT)
    // -------------------------------------------------------------------------

    @Query("SELECT COUNT(*) FROM accounts WHERE isDemoData = 0")
    suspend fun countRealAccounts(): Int

    @Query("SELECT COUNT(*) FROM accounts WHERE isDemoData = 1")
    suspend fun countDemoAccounts(): Int

    @Query("SELECT COUNT(*) FROM accounts")
    suspend fun countAllAccounts(): Int

    @Query("SELECT COUNT(*) FROM categories WHERE isCustom = 1")
    suspend fun countCustomCategories(): Int

    @Query("SELECT COUNT(*) FROM categories WHERE isCustom = 0")
    suspend fun countStructuralDefaultCategories(): Int

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun countAllCategories(): Int

    @Query("SELECT COUNT(*) FROM transactions WHERE isDemoData = 0")
    suspend fun countRealTransactions(): Int

    @Query("SELECT COUNT(*) FROM transactions WHERE isDemoData = 1")
    suspend fun countDemoTransactions(): Int

    @Query("SELECT COUNT(*) FROM transactions")
    suspend fun countAllTransactions(): Int

    @Query("SELECT COUNT(*) FROM vehicles WHERE isDemoData = 0")
    suspend fun countRealVehicles(): Int

    @Query("SELECT COUNT(*) FROM vehicles WHERE isDemoData = 1")
    suspend fun countDemoVehicles(): Int

    @Query("SELECT COUNT(*) FROM vehicles")
    suspend fun countAllVehicles(): Int

    @Query("SELECT COUNT(*) FROM vehicle_events WHERE isDemoData = 0")
    suspend fun countRealVehicleEvents(): Int

    @Query("SELECT COUNT(*) FROM vehicle_events WHERE isDemoData = 1")
    suspend fun countDemoVehicleEvents(): Int

    @Query("SELECT COUNT(*) FROM vehicle_events")
    suspend fun countAllVehicleEvents(): Int

    @Query("SELECT COUNT(*) FROM reimbursements WHERE isDemoData = 0")
    suspend fun countRealReimbursements(): Int

    @Query("SELECT COUNT(*) FROM reimbursements WHERE isDemoData = 1")
    suspend fun countDemoReimbursements(): Int

    @Query("SELECT COUNT(*) FROM reimbursements")
    suspend fun countAllReimbursements(): Int

    @Query("SELECT COUNT(*) FROM financial_periods")
    suspend fun countFinancialPeriods(): Int

    @Query("SELECT COUNT(*) FROM audit_logs WHERE entityType != 'DEMO'")
    suspend fun countNonDemoAuditLogs(): Int

    @Query("SELECT COUNT(*) FROM audit_logs")
    suspend fun countAllAuditLogs(): Int

    @Query("SELECT COUNT(*) FROM adx_import_logs")
    suspend fun countAdxImportLogs(): Int

    @Query("SELECT COUNT(*) FROM adx_package_history")
    suspend fun countAdxPackageHistory(): Int

    @Query("SELECT COUNT(*) FROM adx_entity_mappings")
    suspend fun countAdxEntityMappings(): Int

    @Query("SELECT COUNT(*) FROM adx_conflicts")
    suspend fun countAdxConflicts(): Int

    @Query("SELECT COUNT(*) FROM adx_receipt_history")
    suspend fun countAdxReceiptHistory(): Int

    @Query("SELECT COUNT(*) FROM adx_attachments")
    suspend fun countAdxAttachments(): Int
}
