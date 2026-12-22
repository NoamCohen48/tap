package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.AndroidJobState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class AndroidSystemDumpsTest {
    @Test fun `activities preserve order across displays and task layouts`() {
        // Synthetic excerpts from the android-10.0.0_r1 ActivityStack and
        // android-14.0.0_r1 TaskFragment and RootWindowContainer printers.
        val result = AndroidSystemDumps.activities(
            """
            ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
            Display #3 (activities from top to bottom):
              * Task{b131 #42 type=standard U=0 visible=true}
                * Hist  #1: ActivityRecord{ea0 u0 test.app/.Top t42}
                    state=RESUMED stopped=false
                * Hist  #0: ActivityRecord{ea1 u0 test.app/.Main t42}
                    state=STOPPED stopped=true
            Display #0 (activities from top to bottom):
              Stack #1: type=standard
                Task id #13
                * Hist #0: ActivityRecord{ea2 u0 test.app/.Other t13}
                    state=PAUSED stopped=false
            """.trimIndent(),
        )
        assertEquals(listOf(3, 0), result.map { it.displayId })
        assertEquals(listOf(42, 13), result.map { it.taskId })
        assertEquals(listOf("test.app.Top", "test.app.Main"), result.first().activitiesList.map { it.component.className })
        assertEquals(listOf("RESUMED", "STOPPED"), result.first().activitiesList.map { it.state })
    }

    @Test fun `active services keep foreground facts independently`() {
        // Synthetic android-14.0.0_r1 ActiveServices and ServiceRecord output.
        val result = AndroidSystemDumps.services(
            """
            ACTIVITY MANAGER SERVICES (dumpsys activity services)
              User 0 active services:
              * ServiceRecord{a3 u0 test.app/.One}
                isForeground=true foregroundId=1
                Connections:
              * ServiceRecord{a4 u0 test.app/.Two}
                app=null
              User 0 delayed start services:
              * ServiceRecord{a5 u0 test.app/.Three}
            """.trimIndent(),
            "test.app",
        )
        assertEquals(listOf(true, false), result.map { it.foreground })
    }

    @Test fun `job namespace and scheduler state are independent of job id`() {
        // Synthetic android-14.0.0_r1 JobSchedulerService and JobStatus excerpt.
        val result = AndroidSystemDumps.jobs(
            """
            Registered 1 jobs:
              JOB sync:u0a115/7: test.app/.Update
                u0a115 tag=*job*/test.app/.Update
                Source: uid=u0a115 user=0 pkg=test.app
                JobInfo:
                  Service: test.app/.Update
                Required constraints: CHARGING CONNECTIVITY [0x10000001]
                Satisfied constraints: CHARGING [0x1]
                Ready: false (job=false user=true !pending=true !active=false)

            Pending queue:
              None
            """.trimIndent(),
            "test.app",
        ).single()
        assertEquals("sync", result.namespace)
        assertEquals(7, result.jobId)
        assertEquals(AndroidJobState.ANDROID_JOB_STATE_RUNNING, result.state)
        assertEquals(listOf("CHARGING", "CONNECTIVITY"), result.requiredConstraintsList)
    }

    @Test fun `alarm and exit parsers preserve numeric facts`() {
        // Synthetic android-10.0.0_r1 AlarmManagerService and android-14.0.0_r1 Alarm rows.
        val alarms = AndroidSystemDumps.alarms(
            """
            Current Alarm Manager state:
              Pending alarm batches: 1
                RTC_WAKEUP #0: Alarm{e61 type 0 when 123456 test.app}
                  window=0 repeatInterval=0 count=0 flags=0x0
                ELAPSED_WAKEUP #1: Alarm{e62 type 2 origWhen 234 whenElapsed 345 test.app}
                  window=0 repeatInterval=9000 count=0 flags=0x0
              Pending alarms per uid: []
            """.trimIndent(),
            "test.app",
        )
        assertEquals(listOf(123456L, 234L), alarms.map { it.originalTriggerMs })
        assertEquals(345L, alarms.last().triggerElapsedMs)

        // Synthetic android-11.0.0_r1 and android-14.0.0_r1 ApplicationExitInfo rows.
        val exits = AndroidSystemDumps.exits(
            """
            ACTIVITY MANAGER PROCESS EXIT INFO (dumpsys activity exit-info)
            Last Timestamp of Persistence Into Persistent Storage: 2020-10-03 13:14:15.111
              package: test.app
                Historical Process Exit for userId=0
                  ApplicationExitInfo #0:
                    timestamp=2020-10-03 13:14:15.111
                    pid=42
                    user=0
                    process=test.app
                    reason=3 (LOW_MEMORY)
                    status=0
                  ApplicationExitInfo #1:
                    timestamp=2020-10-03 13:14:15.222 pid=43 realUid=10001 user=0
                    process=test.app:worker reason=10 (USER REQUESTED) subreason=12 (KILL BACKGROUND) status=9
            """.trimIndent(),
        )
        assertEquals(listOf(42, 43), exits.map { it.pid })
        assertEquals(12, exits.last().subreasonCode)
    }

    @Test fun `unknown dumps fail explicitly and known packages can have no live services`() {
        assertFailsWith<AndroidSystemException> { AndroidSystemDumps.activities("device off") }
        assertFailsWith<AndroidSystemException> { AndroidSystemDumps.jobs("Registered 1 jobs:\nredesigned\nPending queue:", "test.app") }
        assertFailsWith<AndroidSystemException> {
            AndroidSystemDumps.services("ACTIVITY MANAGER SERVICES (dumpsys activity services)\nunknown section", "test.app")
        }
        assertFailsWith<AndroidSystemException> {
            AndroidSystemDumps.alarms("Current Alarm Manager state:\nPending alarms per uid: [u0a115:1]", "test.app")
        }
        assertTrue(AndroidSystemDumps.services("ACTIVITY MANAGER SERVICES (dumpsys activity services)\n  (nothing)", "test.app").isEmpty())
    }
}
