package com.example.data.local

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface AccountDao {
    @Query("SELECT * FROM accounts WHERE isActive = 1 ORDER BY type ASC, name ASC")
    fun observeActiveAccounts(): Flow<List<AccountEntity>>

    @Query("SELECT * FROM accounts WHERE isActive = 1")
    suspend fun getActiveAccountsOnce(): List<AccountEntity>

    @Query("SELECT * FROM accounts")
    suspend fun getAllOnce(): List<AccountEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(account: AccountEntity)

    @Query("DELETE FROM accounts WHERE isDemoData = 1")
    suspend fun deleteDemoAccounts()
}

@Dao
interface CategoryDao {
    @Query("SELECT * FROM categories ORDER BY type ASC, name ASC")
    fun observeAll(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories ORDER BY type ASC, name ASC")
    suspend fun getAllOnce(): List<CategoryEntity>

    @Query("SELECT * FROM categories WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): CategoryEntity?

    @Query("SELECT COUNT(*) FROM categories")
    suspend fun count(): Int

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertAll(categories: List<CategoryEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(category: CategoryEntity)

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteById(id: String)
}

@Dao
interface TransactionDao {
    @Query("SELECT * FROM transactions ORDER BY competencyDateMillis DESC, createdAtMillis DESC")
    fun observeAll(): Flow<List<TransactionEntity>>

    @Query("SELECT * FROM transactions")
    suspend fun getAllOnce(): List<TransactionEntity>

    @Query("SELECT * FROM transactions WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE externalRecordId = :externalId LIMIT 1")
    suspend fun getByExternalRecordId(externalId: String): TransactionEntity?

    @Query("SELECT * FROM transactions WHERE reimbursementId = :reimbursementId ORDER BY competencyDateMillis ASC, createdAtMillis ASC")
    suspend fun getByReimbursementId(reimbursementId: String): List<TransactionEntity>

    @Query("SELECT COUNT(*) FROM transactions WHERE categoryId = :categoryId")
    suspend fun countByCategoryId(categoryId: String): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(transaction: TransactionEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(transactions: List<TransactionEntity>)

    @Update
    suspend fun update(transaction: TransactionEntity)

    @Query("DELETE FROM transactions WHERE id = :id")
    suspend fun deleteById(id: String)

    @Query("DELETE FROM transactions WHERE isDemoData = 1")
    suspend fun deleteDemoTransactions()
}

@Dao
interface VehicleDao {
    @Query("SELECT * FROM vehicles ORDER BY name ASC")
    fun observeVehicles(): Flow<List<VehicleEntity>>

    @Query("SELECT * FROM vehicles")
    suspend fun getVehiclesOnce(): List<VehicleEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertVehicle(vehicle: VehicleEntity)

    @Query("SELECT * FROM vehicle_events ORDER BY eventDateMillis DESC")
    fun observeVehicleEvents(): Flow<List<VehicleEventEntity>>

    @Query("SELECT * FROM vehicle_events")
    suspend fun getVehicleEventsOnce(): List<VehicleEventEntity>

    @Query("SELECT * FROM vehicle_events WHERE id = :id LIMIT 1")
    suspend fun getEventById(id: String): VehicleEventEntity?

    @Query("SELECT * FROM vehicle_events WHERE linkedTransactionId = :transactionId LIMIT 1")
    suspend fun findByLinkedTransactionId(transactionId: String): VehicleEventEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertEvent(event: VehicleEventEntity)

    @Query("DELETE FROM vehicle_events WHERE isDemoData = 1")
    suspend fun deleteDemoVehicleEvents()

    @Query("DELETE FROM vehicles WHERE isDemoData = 1")
    suspend fun deleteDemoVehicles()
}

@Dao
interface ReimbursementDao {
    @Query("SELECT * FROM reimbursements ORDER BY createdAtMillis DESC")
    fun observeAll(): Flow<List<ReimbursementEntity>>

    @Query("SELECT * FROM reimbursements ORDER BY createdAtMillis DESC")
    suspend fun getAllOnce(): List<ReimbursementEntity>

    @Query("SELECT * FROM reimbursements WHERE id = :id LIMIT 1")
    suspend fun getById(id: String): ReimbursementEntity?

    @Query("SELECT * FROM reimbursements WHERE linkedCashFlowTransactionId = :transactionId LIMIT 1")
    suspend fun findByLinkedTransactionId(transactionId: String): ReimbursementEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(reimbursement: ReimbursementEntity)

    @Query("DELETE FROM reimbursements WHERE isDemoData = 1")
    suspend fun deleteDemoReimbursements()
}

@Dao
interface PeriodDao {
    @Query("SELECT * FROM financial_periods ORDER BY periodKey DESC")
    fun observePeriods(): Flow<List<FinancialPeriodEntity>>

    @Query("SELECT * FROM financial_periods")
    suspend fun getPeriodsOnce(): List<FinancialPeriodEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(period: FinancialPeriodEntity)
}

@Dao
interface AuditLogDao {
    @Query("SELECT * FROM audit_logs ORDER BY timestampMillis DESC LIMIT 60")
    fun observeRecentLogs(): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE entityType = :entityType AND entityId = :entityId ORDER BY timestampMillis ASC")
    fun observeLogsForEntity(entityType: String, entityId: String): Flow<List<AuditLogEntity>>

    @Query("SELECT * FROM audit_logs WHERE entityType = :entityType AND entityId = :entityId ORDER BY timestampMillis ASC")
    suspend fun getLogsForEntityOnce(entityType: String, entityId: String): List<AuditLogEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(log: AuditLogEntity)
}

@Dao
interface AdxImportDao {
    @Query("SELECT * FROM adx_import_logs ORDER BY importedAtMillis DESC LIMIT 50")
    fun observeImportLogs(): Flow<List<AdxImportLogEntity>>

    @Query("SELECT * FROM adx_import_logs WHERE recordExternalId = :externalId LIMIT 1")
    suspend fun findByExternalId(externalId: String): AdxImportLogEntity?

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insert(log: AdxImportLogEntity): Long
}
