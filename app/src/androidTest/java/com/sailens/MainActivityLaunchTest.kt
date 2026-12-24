package com.sailens

import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.activity.ComponentActivity
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {
    @Test
    fun multipleTaskRequestReturnsToTheRecreatedHost() = checkRelaunch(covered = false)

    @Test
    fun relaunchBringsTheOriginalHostToTheFrontEvenIfCovered() = checkRelaunch(covered = true)

    private fun checkRelaunch(covered: Boolean) {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate()
            lateinit var owner: MainActivity
            val delivered = CountDownLatch(1)
            val resumed = CountDownLatch(1)
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val observer = ActivityLifecycleCallback { activity, stage ->
                if (stage == Stage.RESUMED) {
                    if (activity === owner && delivered.count == 0L) resumed.countDown()
                    // The Compose test activity stands in for another screen on top of Live.
                    if (covered && activity.javaClass == ComponentActivity::class.java) {
                        activity.startActivity(Intent(activity, MainActivity::class.java))
                    }
                }
            }
            try {
                scenario.onActivity {
                    owner = it
                    @Suppress("DEPRECATION")
                    val info = it.packageManager.getActivityInfo(it.componentName, 0)
                    assertEquals(ActivityInfo.LAUNCH_SINGLE_TASK, info.launchMode)
                    monitor.addLifecycleCallback(observer)
                    it.addOnNewIntentListener { delivered.countDown() }
                    if (covered) {
                        it.startActivity(Intent(it, ComponentActivity::class.java))
                    } else {
                        it.startActivity(Intent(it, MainActivity::class.java).apply {
                            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                        })
                    }
                }
                assertTrue("Original host must receive the intent", delivered.await(10, TimeUnit.SECONDS))
                if (covered) assertTrue("Original host must resume", resumed.await(10, TimeUnit.SECONDS))
                scenario.onActivity {
                    assertSame(owner, it)
                    assertEquals(Stage.RESUMED, monitor.getLifecycleStageOf(it))
                }
            } finally {
                instrumentation.runOnMainSync { monitor.removeLifecycleCallback(observer) }
            }
        }
    }
}
