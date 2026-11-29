package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverter
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.model.AccountType
import com.example.domain.model.ExternalSourceSystem
import com.example.domain.model.PeriodStatus
import com.example.domain.model.RecurrenceFrequency
import com.example.domain.model.ReimbursementStatus
import com.example.domain.model.SyncState
import com.example.domain.model.TransactionStatus
import com.example.domain.model.TransactionType
import com.example.domain.model.TripMode
import com.example.domain.model.VehicleCostType

class VexFinTypeConverters {
    @TypeConverter fun fromTransactionType(v: TransactionType): String = v.name
    @TypeConverter fun toTransactionType(v: String): TransactionType = TransactionType.valueOf(v)

    @TypeConverter fun fromTransactionStatus(v: TransactionStatus): String = v.name
    @TypeConverter fun toTransactionStatus(v: String): TransactionStatus = TransactionStatus.valueOf(v)

    @TypeConverter fun fromRecurrence(v: RecurrenceFrequency): String = v.name
    @TypeConverter fun toRecurrence(v: String): RecurrenceFrequency = RecurrenceFrequency.valueOf(v)

    @TypeConverter fun fromAccountType(v: AccountType): String = v.name
    @TypeConverter fun toAccountType(v: String): AccountType = AccountType.valueOf(v)

    @TypeConverter fun fromVehicleCostType(v: VehicleCostType?): String? = v?.name
    @TypeConverter fun toVehicleCostType(v: String?): VehicleCostType? = v?.let { VehicleCostType.valueOf(it) }

    @TypeConverter fun fromTripMode(v: TripMode): String = v.name
    @TypeConverter fun toTripMode(v: String): TripMode = TripMode.valueOf(v)

    @TypeConverter fun fromReimbursementStatus(v: ReimbursementStatus): String = v.name
    @TypeConverter fun toReimbursementStatus(v: String): ReimbursementStatus = ReimbursementStatus.valueOf(v)

    @TypeConverter fun fromPeriodStatus(v: PeriodStatus): String = v.name
    @TypeConverter fun toPeriodStatus(v: String): PeriodStatus = PeriodStatus.valueOf(v)

    @TypeConverter fun fromExternalSource(v: ExternalSourceSystem): String = v.name
    @TypeConverter fun toExternalSource(v: String): ExternalSourceSystem = ExternalSourceSystem.valueOf(v)

    @TypeConverter fun fromSyncState(v: SyncState): String = v.name
    @TypeConverter fun toSyncState(v: String): SyncState = SyncState.valueOf(v)
}

@Database(
    entities = [
        AccountEntity::class,
        CategoryEntity::class,
        TransactionEntity::class,
        VehicleEntity::class,
        VehicleEventEntity::class,
        ReimbursementEntity::class,
        FinancialPeriodEntity::class,
        AuditLogEntity::class,
        AdxImportLogEntity::class,
        AdxPackageHistoryEntity::class,
        AdxEntityMappingEntity::class,
        AdxConflictEntity::class,
        AdxReceiptHistoryEntity::class,
        AdxAttachmentEntity::class
    ],
    version = 3,
    exportSchema = false
)
@TypeConverters(VexFinTypeConverters::class)
abstract class VexFinDatabase : RoomDatabase() {
    abstract fun accountDao(): AccountDao
    abstract fun categoryDao(): CategoryDao
    abstract fun transactionDao(): TransactionDao
    abstract fun vehicleDao(): VehicleDao
    abstract fun reimbursementDao(): ReimbursementDao
    abstract fun periodDao(): PeriodDao
    abstract fun auditLogDao(): AuditLogDao
    abstract fun adxImportDao(): AdxImportDao
    abstract fun adxReceiverDao(): AdxReceiverDao
    abstract fun backupDao(): VexFinBackupDao

    companion object {
        const val DATABASE_NAME = "vexfin_independent.db"
        const val CURRENT_VERSION = 3

        @Volatile
        private var instance: VexFinDatabase? = null

        /**
         * Explicit non-destructive Room migration v1 -> v2 for VexFin ADX 1.0 Receiver tables.
         * Preserves 100% of existing v1 financial tables and records untouched.
         */
        val MIGRATION_1_2: Migration = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `adx_package_history` (
                        `packageId` TEXT NOT NULL,
                        `sourceApp` TEXT NOT NULL,
                        `protocolVersion` TEXT NOT NULL,
                        `syncType` TEXT NOT NULL,
                        `profile` TEXT NOT NULL,
                        `packageDigest` TEXT NOT NULL,
                        `overallStatus` TEXT NOT NULL,
                        `confirmedCursor` TEXT,
                        `acceptedCount` INTEGER NOT NULL,
                        `updatedCount` INTEGER NOT NULL,
                        `duplicateCount` INTEGER NOT NULL,
                        `deletedCount` INTEGER NOT NULL,
                        `rejectedCount` INTEGER NOT NULL,
                        `conflictCount` INTEGER NOT NULL,
                        `processedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`packageId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_package_history_sourceApp_processedAtMillis` ON `adx_package_history` (`sourceApp`, `processedAtMillis`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_package_history_packageDigest` ON `adx_package_history` (`packageDigest`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `adx_entity_mappings` (
                        `syncUuid` TEXT NOT NULL,
                        `sourceApp` TEXT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `localTable` TEXT NOT NULL,
                        `localEntityId` TEXT NOT NULL,
                        `secondaryLocalId` TEXT,
                        `contentDigest` TEXT NOT NULL,
                        `recordVersion` INTEGER NOT NULL,
                        `lastChangeId` TEXT,
                        `lastPackageId` TEXT NOT NULL,
                        `isDeleted` INTEGER NOT NULL,
                        `metadataJson` TEXT NOT NULL,
                        `updatedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`syncUuid`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_entity_mappings_entityType_localEntityId` ON `adx_entity_mappings` (`entityType`, `localEntityId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_entity_mappings_sourceApp_entityType` ON `adx_entity_mappings` (`sourceApp`, `entityType`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_entity_mappings_lastChangeId` ON `adx_entity_mappings` (`lastChangeId`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `adx_conflicts` (
                        `id` TEXT NOT NULL,
                        `packageId` TEXT NOT NULL,
                        `changeId` TEXT,
                        `syncUuid` TEXT NOT NULL,
                        `entityType` TEXT NOT NULL,
                        `conflictCode` TEXT NOT NULL,
                        `reason` TEXT NOT NULL,
                        `resolutionStatus` TEXT NOT NULL,
                        `createdAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`id`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_conflicts_packageId` ON `adx_conflicts` (`packageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_conflicts_syncUuid` ON `adx_conflicts` (`syncUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_conflicts_resolutionStatus` ON `adx_conflicts` (`resolutionStatus`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `adx_receipt_history` (
                        `receiptId` TEXT NOT NULL,
                        `packageId` TEXT NOT NULL,
                        `sourceApp` TEXT NOT NULL,
                        `destinationApp` TEXT NOT NULL,
                        `protocolVersion` TEXT NOT NULL,
                        `syncType` TEXT NOT NULL,
                        `overallStatus` TEXT NOT NULL,
                        `confirmedCursor` TEXT,
                        `packageDigest` TEXT NOT NULL,
                        `receiptJson` TEXT NOT NULL,
                        `signatureBase64` TEXT NOT NULL,
                        `createdAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`receiptId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_receipt_history_packageId` ON `adx_receipt_history` (`packageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_receipt_history_createdAtMillis` ON `adx_receipt_history` (`createdAtMillis`)")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `adx_attachments` (
                        `attachmentId` TEXT NOT NULL,
                        `relatedSyncUuid` TEXT NOT NULL,
                        `originalName` TEXT NOT NULL,
                        `mimeType` TEXT NOT NULL,
                        `sizeBytes` INTEGER NOT NULL,
                        `sha256` TEXT NOT NULL,
                        `localPrivatePath` TEXT NOT NULL,
                        `packageId` TEXT NOT NULL,
                        `importedAtMillis` INTEGER NOT NULL,
                        PRIMARY KEY(`attachmentId`)
                    )
                    """.trimIndent()
                )
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_attachments_relatedSyncUuid` ON `adx_attachments` (`relatedSyncUuid`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_attachments_packageId` ON `adx_attachments` (`packageId`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_adx_attachments_sha256` ON `adx_attachments` (`sha256`)")
            }
        }

        /**
         * Additive non-destructive migration v2 -> v3:
         * - Logical archive column on categories (`isArchived`)
         * - Composite index on `audit_logs(entityType, entityId)` for per-transaction history
         */
        val MIGRATION_2_3: Migration = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE `categories` ADD COLUMN `isArchived` INTEGER NOT NULL DEFAULT 0")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_audit_logs_entityType_entityId` ON `audit_logs` (`entityType`, `entityId`)")
            }
        }

        fun createRevisionCallback(): RoomDatabase.Callback = object : RoomDatabase.Callback() {
            override fun onOpen(db: SupportSQLiteDatabase) {
                super.onOpen(db)
                VexFinRevisionSqliteBridge.ensureInstalled(db)
            }
        }

        fun getInstance(context: Context): VexFinDatabase {
            return instance ?: synchronized(this) {
                instance ?: run {
                    // Create verified binary backup before any Room upgrade executes
                    DatabaseBackupGuard.createPreMigrationBackupIfNeeded(
                        context = context.applicationContext,
                        dbName = DATABASE_NAME,
                        targetVersion = CURRENT_VERSION
                    )
                    Room.databaseBuilder(
                        context.applicationContext,
                        VexFinDatabase::class.java,
                        DATABASE_NAME
                    )
                        .addMigrations(MIGRATION_1_2, MIGRATION_2_3)
                        .addCallback(createRevisionCallback())
                        .build()
                        .also { instance = it }
                }
            }
        }

        /**
         * Structural default categories only (no fake transactions or fictitious balances).
         */
        fun defaultStructuralCategories(): List<CategoryEntity> = listOf(
            CategoryEntity("cat_inc_salary", "Salário / Pró-Labore", TransactionType.INCOME, "work", 0xFF00E676),
            CategoryEntity("cat_inc_services", "Serviços & Honorários", TransactionType.INCOME, "receipt", 0xFF2EE59D),
            CategoryEntity("cat_inc_invest", "Rendimentos", TransactionType.INCOME, "trending_up", 0xFF38BDF8),
            CategoryEntity("cat_inc_reimb", "Reembolso Deslocamento", TransactionType.INCOME, "directions_car", 0xFF10B981, isVehicleCategory = true),
            CategoryEntity("cat_inc_other", "Outro", TransactionType.INCOME, "more_horiz", 0xFF94A3B8),
            CategoryEntity("cat_exp_housing", "Moradia & Contas", TransactionType.EXPENSE, "home", 0xFFFF4557),
            CategoryEntity("cat_exp_food", "Alimentação", TransactionType.EXPENSE, "restaurant", 0xFFFF6B6B),
            CategoryEntity("cat_exp_fuel", "Abastecimento", TransactionType.EXPENSE, "local_gas_station", 0xFFF59E0B, isVehicleCategory = true),
            CategoryEntity("cat_exp_maint", "Manutenção Veicular", TransactionType.EXPENSE, "build", 0xFFEF4444, isVehicleCategory = true),
            CategoryEntity("cat_exp_toll", "Pedágios", TransactionType.EXPENSE, "toll", 0xFFFB923C, isVehicleCategory = true),
            CategoryEntity("cat_exp_vehicle_op", "Operacional Veículo", TransactionType.EXPENSE, "directions_car", 0xFFEC4899, isVehicleCategory = true),
            CategoryEntity("cat_exp_health", "Saúde & Bem-estar", TransactionType.EXPENSE, "favorite", 0xFF38BDF8),
            CategoryEntity("cat_exp_tech", "Tecnologia & Assinaturas", TransactionType.EXPENSE, "devices", 0xFFA78BFA),
            CategoryEntity("cat_exp_other", "Outro", TransactionType.EXPENSE, "more_horiz", 0xFF94A3B8),
            CategoryEntity("cat_trf_internal", "Transferência Interna", TransactionType.TRANSFER, "swap_horiz", 0xFF94A3B8)
        )
    }
}
