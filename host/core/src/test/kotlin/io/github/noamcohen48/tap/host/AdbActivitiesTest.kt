package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest

class AdbActivitiesTest {
    private val serial = "emulator-5554"

    @Test
    fun `an exiting activity or an emptied task still counts until it is gone`() =
        runBlocking<Unit> {
            // API 34 after `pm clear`: the process is dead, the task and its record linger.
            val exiting =
                """
                ACTIVITY MANAGER ACTIVITIES (dumpsys activity activities)
                Display #0 (activities from top to bottom):
                  * Task{ad960a2 #794 type=standard A=10198:com.example U=0 visible=false sz=1}
                    * Hist  #0: ActivityRecord{1017c6d u0 com.example/.MainActivity t794 f} isExiting}
                  * Task{1e0bb8 #1 type=home ?? U=0 visible=true sz=1}
                    * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                """.trimIndent()
            assertTrue(scriptedAdb(exiting).activities.hasTaskOrActivity(serial, "com.example"))
            // Gone: only other packages' records and non-record mentions remain.
            val gone =
                """
                * Task{1e0bb8 #1 type=home ?? U=0 visible=true sz=1}
                  * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                mLastFocusedRootTask=Task{ad960a2 #794 type=standard A=10198:com.example}
                  source=ActivityRecord{416ef61 u0 com.example/.MainActivity t793} SCREEN_ORIENTATION_UNSPECIFIED
                """.trimIndent()
            assertFalse(scriptedAdb(gone).activities.hasTaskOrActivity(serial, "com.example"))

            // API 34 after `pm clear`: the records are force-removed, the emptied task waits for
            // its destroy timeout (which kills a process a launch started meanwhile).
            val emptiedTask =
                """
                * Task{d77087b #11 type=standard A=10194:com.example U=0 visible=false visibleRequested=false mode=fullscreen translucent=true sz=0}
                * Task{1e0bb8 #1 type=home ?? U=0 visible=true sz=1}
                  * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                """.trimIndent()
            assertTrue(scriptedAdb(emptiedTask).activities.hasTaskOrActivity(serial, "com.example"))
            // API 29's TaskRecord with a bare affinity, and a task named by its intent instead.
            assertTrue(scriptedAdb("  * TaskRecord{a1b2c3 #12 A=com.example U=0 StackId=3 sz=0}").activities.hasTaskOrActivity(serial, "com.example"))
            assertTrue(
                scriptedAdb(
                    "  * Task{3ec4d83 #7 type=standard I=com.example/.MainActivity U=0 sz=0}",
                ).activities.hasTaskOrActivity(serial, "com.example"),
            )
            // Another package whose name starts with this one's is not this one's task.
            val other =
                """
                * Task{d77087b #11 type=standard A=10195:com.example.launcher U=0 visible=true sz=1}
                * TaskRecord{a1b2c3 #12 A=com.example.other U=0 StackId=3 sz=1}
                * Task{3ec4d83 #7 type=home I=com.example.launcher/.Home U=0 sz=1}
                """.trimIndent()
            assertFalse(scriptedAdb(other).activities.hasTaskOrActivity(serial, "com.example"))

            // API 34 after force-stop with a runtime permission dialog open: the dialog stays in
            // the app's task for good, and nothing of the package is left.
            val dialog =
                """
                  * Task{214f226 #192 type=standard A=10191:com.example U=0 visible=true sz=1}
                    * Hist  #0: ActivityRecord{edeb33 u0 com.google.android.permissioncontroller/com.android.permissioncontroller.permission.ui.GrantPermissionsActivity t192}
                  * Task{1e0bb8 #1 type=home ?? U=0 visible=false sz=1}
                    * Hist  #0: ActivityRecord{77a1d1 u0 com.example.launcher/.Home t1}
                ActivityTaskSupervisor state:
                    * Task{214f226 #192 type=standard A=10191:com.example U=0 visible=true sz=1}
                    * Task{1e0bb8 #1 type=home ?? U=0 visible=false sz=1}
                """.trimIndent()
            // The hierarchy lists the task a second time without its records: still the dialog's.
            assertFalse(scriptedAdb(dialog).activities.hasTaskOrActivity(serial, "com.example"))
            // While the app's own activity is still under the dialog, it counts.
            val under =
                dialog
                    .replace("Hist  #0: ActivityRecord{edeb33", "Hist  #1: ActivityRecord{edeb33")
                    .replace("t192}\n", "t192}\n    * Hist  #0: ActivityRecord{9c748a9 u0 com.example/.MainActivity t192}\n")
            assertTrue(scriptedAdb(under).activities.hasTaskOrActivity(serial, "com.example"))
            // Another task of the package still counts while the dialog's does not.
            assertTrue(scriptedAdb(emptiedTask.lines().first() + "\n" + dialog).activities.hasTaskOrActivity(serial, "com.example"))

            // The same on API 29: a `TaskRecord`, its record list and intent, and a second,
            // record-less listing under "Running activities" (no `* `, so not a task header).
            val dialog29 =
                """
                Task id #812
                mBounds=Rect(0, 0 - 0, 0)
                * TaskRecord{8e5a3d1 #812 A=com.example U=0 StackId=45 sz=1}
                  affinity=com.example
                  intent={act=android.intent.action.MAIN cat=[android.intent.category.LAUNCHER] flg=0x10000000 cmp=com.example/.MainActivity}
                  realActivity=com.example/.MainActivity
                  Activities=[ActivityRecord{c41f0e2 u0 com.google.android.permissioncontroller/com.android.packageinstaller.permission.ui.GrantPermissionsActivity t812}]
                  * Hist #0: ActivityRecord{c41f0e2 u0 com.google.android.permissioncontroller/com.android.packageinstaller.permission.ui.GrantPermissionsActivity t812}
                      packageName=com.google.android.permissioncontroller processName=com.google.android.permissioncontroller

                Running activities (most recent first):
                  TaskRecord{8e5a3d1 #812 A=com.example U=0 StackId=45 sz=1}
                    Run #0: ActivityRecord{c41f0e2 u0 com.google.android.permissioncontroller/com.android.packageinstaller.permission.ui.GrantPermissionsActivity t812}
                """.trimIndent()
            assertFalse(scriptedAdb(dialog29).activities.hasTaskOrActivity(serial, "com.example"))
            val under29 =
                dialog29.replace("Hist #0: ActivityRecord{c41f0e2", "Hist #1: ActivityRecord{c41f0e2").replace(
                    "processName=com.google.android.permissioncontroller\n",
                    "processName=com.google.android.permissioncontroller\n      * Hist #0: ActivityRecord{5d6e7f u0 com.example/.MainActivity t812}\n",
                )
            assertTrue(scriptedAdb(under29).activities.hasTaskOrActivity(serial, "com.example"))
        }

    @Test
    fun `launcher activity is the last resolved component of the package or null`() =
        runTest {
            val cmd = "shell cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.LAUNCHER com.example"
            val adb = FakeAdb(mapOf(cmd to ok("priority=0 preferredOrder=0 match=0x108000\ncom.example/.MainActivity")))
            assertEquals("com.example/.MainActivity", adb.activities.launcherActivity(serial, "com.example"))
            val none = FakeAdb(mapOf(cmd to ok("No activity found")))
            assertNull(none.activities.launcherActivity(serial, "com.example"))
        }
}
