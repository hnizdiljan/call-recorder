package cz.hnizdil.callrecorder.recording

import android.app.job.JobInfo
import android.app.job.JobScheduler
import android.content.ComponentName
import androidx.test.platform.app.InstrumentationRegistry
import cz.hnizdil.callrecorder.processing.freeWifi
import org.junit.Assert.assertEquals
import org.junit.Test

/** Plánovač v telefonu musí požadavek na síť pro zálohu přijmout; Robolectric to neověří. */
class BackupNetworkRequestTest {
    @Test
    fun schedulerAcceptsFreeWifi() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val jobs = context.getSystemService(JobScheduler::class.java).forNamespace("test")
        val service = ComponentName(context, "androidx.work.impl.background.systemjob.SystemJobService")
        val job = JobInfo.Builder(1, service).setRequiredNetwork(freeWifi()).setMinimumLatency(600_000).build()
        assertEquals(JobScheduler.RESULT_SUCCESS, jobs.schedule(job))
        jobs.cancelAll()
    }
}
