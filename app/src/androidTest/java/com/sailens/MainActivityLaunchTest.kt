package com.sailens

import android.content.Intent
import android.content.pm.ActivityInfo
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(AndroidJUnit4::class)
class MainActivityLaunchTest {
    @Test
    fun relaunchReusesTheTopAndAForcedSecondTaskCannotAttachAnotherHost() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            scenario.recreate()
            lateinit var owner: MainActivity
            scenario.onActivity {
                owner = it
                @Suppress("DEPRECATION")
                val info = it.packageManager.getActivityInfo(it.componentName, 0)
                assertEquals(ActivityInfo.LAUNCH_SINGLE_TOP, info.launchMode)
            }
            val monitor = ActivityLifecycleMonitorRegistry.getInstance()
            val handled = CountDownLatch(1)
            var secondStarted = false
            val callback = ActivityLifecycleCallback { activity, stage ->
                if (activity is MainActivity && activity !== owner) {
                    if (stage == Stage.STARTED) secondStarted = true
                    if (stage == Stage.DESTROYED) handled.countDown()
                }
            }
            instrumentation.runOnMainSync {
                monitor.addLifecycleCallback(callback)
                // Some task managers deliver even a multiple-task request to the current top.
                owner.addOnNewIntentListener { handled.countDown() }
            }
            try {
                scenario.onActivity {
                    it.startActivity(Intent(it, MainActivity::class.java).apply {
                        flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK
                    })
                }
                assertTrue(handled.await(10, TimeUnit.SECONDS))
                assertFalse(secondStarted)
                scenario.onActivity {
                    assertSame(owner, it)
                    assertFalse(it.isFinishing)
                }
            } finally {
                instrumentation.runOnMainSync { monitor.removeLifecycleCallback(callback) }
            }
        }
    }
}
