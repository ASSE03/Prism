package com.prism.music.data

import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.prism.music.OwnWorkManager
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The hourly account read: scheduled signed in and off a TV, cancelled on sign-out, hourly with network + battery rules. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = android.app.Application::class)
class AccountPullWorkerTest {
    @get:Rule val workManager = OwnWorkManager()

    private val context get() = RuntimeEnvironment.getApplication()
    private val jobs get() = AccountPullWorker.AppJobs(context)

    private fun infos(): List<WorkInfo> =
        WorkManager.getInstance(context).getWorkInfosForUniqueWork(AccountPullWorker.workName()).get()
            .filter { it.state == WorkInfo.State.ENQUEUED || it.state == WorkInfo.State.RUNNING }

    @Test fun scheduledWhenSignedInOffATv() {
        AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs)
        val i = infos().single()
        assertTrue(i.constraints.requiredNetworkType == androidx.work.NetworkType.CONNECTED)
        assertTrue(i.constraints.requiresBatteryNotLow())
        assertEquals(60 * 60_000L, i.periodicityInfo?.repeatIntervalMillis)
    }

    @Test fun notScheduledOnATv() {
        AccountPullWorker.keepScheduled(signedIn = true, isTv = true, jobs = jobs)
        assertTrue(infos().isEmpty())
    }

    @Test fun notScheduledSignedOut() {
        AccountPullWorker.keepScheduled(signedIn = false, isTv = false, jobs = jobs)
        assertTrue(infos().isEmpty())
    }

    @Test fun cancelledOnSignOut() {
        AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs)
        assertEquals(1, infos().size)
        AccountPullWorker.keepScheduled(signedIn = false, isTv = false, jobs = jobs)
        assertTrue(infos().isEmpty())
    }

    @Test fun signingInTwiceKeepsOneJob() {
        repeat(2) { AccountPullWorker.keepScheduled(signedIn = true, isTv = false, jobs = jobs) }
        assertEquals(1, infos().size)
    }
}
