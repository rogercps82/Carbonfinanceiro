package com.example.data.local

import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.domain.backup.SqliteRevisionState

/**
 * Abstraction for reading and atomically advancing the persistent database revision counter.
 */
interface VexFinRevisionSource {
    suspend fun readRevisionState(): SqliteRevisionState
    fun readRevisionStateInActiveTxOrDb(): SqliteRevisionState
    suspend fun bumpRevision(reason: String, nowMillis: Long = System.currentTimeMillis()): Long
    fun suppressTriggersInsideActiveTx()
    fun finishRestoreRevisionBumpInsideActiveTx(nowMillis: Long): Long
}

/**
 * Preserves Room v3 schema & migration compatibility while guaranteeing ACID-synchronized
 * revision detection inside SQLite for EVERY write path (Repository, direct DAO, ADX, Restore).
 *
 * Uses a non-Room internal control table (`_vexfin_revision_state`) and `AFTER INSERT / UPDATE / DELETE`
 * triggers across all 14 Room v3 tables. Because triggers run inside SQLite's transaction:
 * - Rolled-back transactions or crashes mid-write NEVER advance `data_revision`.
 * - Committed writes from ANY DAO or background job ALWAYS advance `data_revision` atomically.
 * - Initial structural default categories (`isCustom = 0`) seeded on an empty DB do NOT falsely mark dirty.
 */
object VexFinRevisionSqliteBridge {

    const val REVISION_TABLE = "_vexfin_revision_state"

    val TRACKED_TABLES: List<String> = listOf(
        "accounts",
        "categories",
        "transactions",
        "vehicles",
        "vehicle_events",
        "reimbursements",
        "financial_periods",
        "audit_logs",
        "adx_import_logs",
        "adx_package_history",
        "adx_entity_mappings",
        "adx_conflicts",
        "adx_receipt_history",
        "adx_attachments"
    )

    private val GENERAL_TABLES: List<String> = TRACKED_TABLES.filter { it != "categories" }

    fun ensureInstalled(db: SupportSQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE IF NOT EXISTS `$REVISION_TABLE` (
                `id` INTEGER PRIMARY KEY CHECK (`id` = 1),
                `data_revision` INTEGER NOT NULL DEFAULT 0,
                `last_change_reason` TEXT,
                `last_changed_at_millis` INTEGER NOT NULL DEFAULT 0,
                `suppress_triggers` INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            INSERT OR IGNORE INTO `$REVISION_TABLE` (`id`, `data_revision`, `last_change_reason`, `last_changed_at_millis`, `suppress_triggers`)
            VALUES (1, 0, NULL, 0, 0)
            """.trimIndent()
        )
        // Safety recovery: if a malformed crash somehow left suppress_triggers = 1 outside a tx, reset cleanly on open.
        if (!db.inTransaction()) {
            db.execSQL("UPDATE `$REVISION_TABLE` SET `suppress_triggers` = 0 WHERE `id` = 1 AND `suppress_triggers` != 0")
        }

        GENERAL_TABLES.forEach { table ->
            val escapedTable = table
            listOf("INSERT", "UPDATE", "DELETE").forEach { op ->
                val triggerName = "_vexfin_rev_${escapedTable}_${op.lowercase()}"
                db.execSQL("DROP TRIGGER IF EXISTS `$triggerName`")
                db.execSQL(
                    """
                    CREATE TRIGGER `$triggerName`
                    AFTER $op ON `$escapedTable`
                    WHEN (SELECT `suppress_triggers` FROM `$REVISION_TABLE` WHERE `id` = 1) = 0
                    BEGIN
                        UPDATE `$REVISION_TABLE`
                        SET `data_revision` = `data_revision` + 1,
                            `last_change_reason` = '${escapedTable}_$op',
                            `last_changed_at_millis` = CAST(strftime('%s', 'now') AS INTEGER) * 1000
                        WHERE `id` = 1;
                    END
                    """.trimIndent()
                )
            }
        }

        // Special-case triggers on `categories` so idempotent structural defaults (`isCustom = 0`)
        // on startup do NOT bump revision on an empty DB, while user custom categories & edits DO.
        db.execSQL("DROP TRIGGER IF EXISTS `_vexfin_rev_categories_insert`")
        db.execSQL(
            """
            CREATE TRIGGER `_vexfin_rev_categories_insert`
            AFTER INSERT ON `categories`
            WHEN (SELECT `suppress_triggers` FROM `$REVISION_TABLE` WHERE `id` = 1) = 0
                 AND NEW.`isCustom` = 1
            BEGIN
                UPDATE `$REVISION_TABLE`
                SET `data_revision` = `data_revision` + 1,
                    `last_change_reason` = 'categories_INSERT',
                    `last_changed_at_millis` = CAST(strftime('%s', 'now') AS INTEGER) * 1000
                WHERE `id` = 1;
            END
            """.trimIndent()
        )

        db.execSQL("DROP TRIGGER IF EXISTS `_vexfin_rev_categories_update`")
        db.execSQL(
            """
            CREATE TRIGGER `_vexfin_rev_categories_update`
            AFTER UPDATE ON `categories`
            WHEN (SELECT `suppress_triggers` FROM `$REVISION_TABLE` WHERE `id` = 1) = 0
                 AND (
                    OLD.`isCustom` = 1 OR NEW.`isCustom` = 1
                    OR OLD.`name` != NEW.`name`
                    OR OLD.`isArchived` != NEW.`isArchived`
                    OR OLD.`iconKey` != NEW.`iconKey`
                    OR OLD.`colorHex` != NEW.`colorHex`
                 )
            BEGIN
                UPDATE `$REVISION_TABLE`
                SET `data_revision` = `data_revision` + 1,
                    `last_change_reason` = 'categories_UPDATE',
                    `last_changed_at_millis` = CAST(strftime('%s', 'now') AS INTEGER) * 1000
                WHERE `id` = 1;
            END
            """.trimIndent()
        )

        db.execSQL("DROP TRIGGER IF EXISTS `_vexfin_rev_categories_delete`")
        db.execSQL(
            """
            CREATE TRIGGER `_vexfin_rev_categories_delete`
            AFTER DELETE ON `categories`
            WHEN (SELECT `suppress_triggers` FROM `$REVISION_TABLE` WHERE `id` = 1) = 0
                 AND OLD.`isCustom` = 1
            BEGIN
                UPDATE `$REVISION_TABLE`
                SET `data_revision` = `data_revision` + 1,
                    `last_change_reason` = 'categories_DELETE',
                    `last_changed_at_millis` = CAST(strftime('%s', 'now') AS INTEGER) * 1000
                WHERE `id` = 1;
            END
            """.trimIndent()
        )
    }

    fun readState(db: SupportSQLiteDatabase): SqliteRevisionState {
        ensureTableExistsFast(db)
        db.query("SELECT `data_revision`, `last_change_reason`, `last_changed_at_millis` FROM `$REVISION_TABLE` WHERE `id` = 1")
            .use { cursor ->
                if (!cursor.moveToFirst()) return SqliteRevisionState()
                val rev = cursor.getLong(0)
                val reason = if (cursor.isNull(1)) null else cursor.getString(1)
                val ts = cursor.getLong(2)
                return SqliteRevisionState(
                    dataRevision = rev,
                    lastChangeReason = reason,
                    lastChangedAtMillis = ts
                )
            }
    }

    fun bumpNonRoomRevision(
        db: SupportSQLiteDatabase,
        reason: String,
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        ensureInstalled(db)
        db.beginTransaction()
        try {
            db.execSQL(
                "UPDATE `$REVISION_TABLE` SET `data_revision` = `data_revision` + 1, `last_change_reason` = ?, `last_changed_at_millis` = ? WHERE `id` = 1",
                arrayOf<Any>(reason, nowMillis)
            )
            val newRev = readState(db).dataRevision
            db.setTransactionSuccessful()
            return newRev
        } finally {
            db.endTransaction()
        }
    }

    fun suppressTriggersInsideActiveTx(db: SupportSQLiteDatabase) {
        ensureInstalled(db)
        db.execSQL("UPDATE `$REVISION_TABLE` SET `suppress_triggers` = 1 WHERE `id` = 1")
    }

    fun finishRestoreRevisionBumpInsideActiveTx(
        db: SupportSQLiteDatabase,
        nowMillis: Long = System.currentTimeMillis()
    ): Long {
        ensureTableExistsFast(db)
        db.execSQL(
            "UPDATE `$REVISION_TABLE` SET `suppress_triggers` = 0, `data_revision` = `data_revision` + 1, `last_change_reason` = ?, `last_changed_at_millis` = ? WHERE `id` = 1",
            arrayOf<Any>("RESTORE_COMPLETED", nowMillis)
        )
        return readState(db).dataRevision
    }

    private fun ensureTableExistsFast(db: SupportSQLiteDatabase) {
        db.query("SELECT name FROM sqlite_master WHERE type='table' AND name='$REVISION_TABLE'").use { c ->
            if (!c.moveToFirst()) {
                ensureInstalled(db)
            }
        }
    }
}

/**
 * Room-backed implementation of [VexFinRevisionSource].
 */
class RoomSqliteRevisionSource(
    private val database: VexFinDatabase
) : VexFinRevisionSource {

    override suspend fun readRevisionState(): SqliteRevisionState =
        VexFinRevisionSqliteBridge.readState(database.openHelper.readableDatabase)

    override fun readRevisionStateInActiveTxOrDb(): SqliteRevisionState =
        VexFinRevisionSqliteBridge.readState(database.openHelper.writableDatabase)

    override suspend fun bumpRevision(reason: String, nowMillis: Long): Long =
        VexFinRevisionSqliteBridge.bumpNonRoomRevision(
            db = database.openHelper.writableDatabase,
            reason = reason,
            nowMillis = nowMillis
        )

    override fun suppressTriggersInsideActiveTx() {
        VexFinRevisionSqliteBridge.suppressTriggersInsideActiveTx(database.openHelper.writableDatabase)
    }

    override fun finishRestoreRevisionBumpInsideActiveTx(nowMillis: Long): Long =
        VexFinRevisionSqliteBridge.finishRestoreRevisionBumpInsideActiveTx(
            db = database.openHelper.writableDatabase,
            nowMillis = nowMillis
        )
}
