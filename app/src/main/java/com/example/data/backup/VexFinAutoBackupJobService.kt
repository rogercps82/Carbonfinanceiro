package com.example.data.backup

import android.annotation.SuppressLint
import android.app.job.JobInfo
import android.app.job.JobParameters
import android.app.job.JobScheduler
import android.app.job.JobService
import android.content.ComponentName
import android.content.Context
import com.example.data.local.RoomSqliteRevisionSource
import com.example.data.local.VexFinDatabase
import com.example.integration.adx.AndroidKeystoreAdxTrustStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Native Android SDK [JobService] providing OS-managed background execution & crash-recovery
 * for VexFin internal auto-backups without adding external Gradle dependencies.
 */
@SuppressLint("SpecifyJobSchedulerIdRange")
class VexFinAutoBackupJobService : JobService() {

    private var jobScope: CoroutineScope? = null

    override fun onStartJob(params: JobParameters?): Boolean {
        val appCtx = applicationContext
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        jobScope = scope
        scope.launch {
            var rescheduleNeeded = false
            try {
                val database = VexFinDatabase.getInstance(appCtx)
                val trustStore = AndroidKeystoreAdxTrustStore(appCtx)
                val manager = VexFinBackupManager.create(
                    context = appCtx,
                    database = database,
                    adxTrustStore = trustStore
                )
                val coordinator = VexFinBackupCoordinator(
                    filesDir = appCtx.filesDir,
                    backupManager = manager,
                    revisionSource = RoomSqliteRevisionSource(database),
                    debounceMillis = 0L
                )
                coordinator.initializeAndSyncWithDatabase()
                coordinator.runAutoBackupNow(triggerSource = "JOB_SCHEDULER")
                val after = coordinator.state.value
                rescheduleNeeded = after.currentRevision > after.lastAutoBackupRevision
            } catch (_: Throwable) {
                rescheduleNeeded = true
            } finally {
                jobFinished(params, rescheduleNeeded)
            }
        }
        return true
    }

    override fun onStopJob(params: JobParameters?): Boolean {
        jobScope?.cancel()
        jobScope = null
        // Reschedule if OS preempted before backup finished
        return true
    }

    companion object {
        private const val JOB_ID = 74021

        fun schedule(context: Context, minimumLatencyMs: Long = 3_000L) {
            try {
                val scheduler = context.getSystemService(Context.JOB_SCHEDULER_SERVICE) as? JobScheduler
                    ?: return
                val component = ComponentName(context, VexFinAutoBackupJobService::class.java)
                val info = JobInfo.Builder(JOB_ID, component)
                    .setMinimumLatency(minimumLatencyMs.coerceAtLeast(0L))
                    .setBackoffCriteria(30_000L, JobInfo.BACKOFF_POLICY_EXPONENTIAL)
                    .build()
                scheduler.schedule(info)
            } catch (_: Throwable) {
                // Non-fatal in Robolectric/test sandboxes where JobScheduler may restrict scheduling
            }
        }
    }
}
