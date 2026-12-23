package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** Synthetic dumps, written from the print statements of the AndroidX fragment releases they name. */
class AndroidFragmentDumpTest {
    private fun activities(dump: String, api: Int = 34) = AndroidFragmentDump.activities(dump, "test.app", api)

    private fun fields(
        indent: String, who: String, tag: String? = null, state: Int = 7, added: Boolean = true, hidden: Boolean = false, index: String = "",
    ) = """
        |mFragmentId=#7f08 mContainerId=#7f08 mTag=$tag
        |mState=$state ${index}mWho=$who mBackStackNesting=1
        |mAdded=$added mRemoving=false mFromLayout=false mInLayout=false
        |mHidden=$hidden mDetached=false mMenuVisible=true mHasMenu=false
        |mRetainInstance=false mUserVisibleHint=true
    """.trimMargin().prependIndent(indent)

    private fun misc(indent: String, state: Int) = """
        |FragmentManager misc state:
        |  mHost=androidx.fragment.app.FragmentActivity${'$'}HostCallbacks@1
        |  mContainer=androidx.fragment.app.FragmentActivity${'$'}HostCallbacks@1
        |  mCurState=$state mStateSaved=false mStopped=false mDestroyed=false
    """.trimMargin().prependIndent(indent)

    private fun child(indent: String, state: Int) =
        "${indent}Child FragmentManager{c in Any{1}}}:\n${indent}  Back Stack Index: 0\n" + misc("$indent  ", state)

    private fun activity(manager: String, resumed: Boolean = true, name: String = ".Main") = """
        |  ACTIVITY test.app/$name 1a2b pid=123 userId=0 uid=10100 displayId=0
        |    Local Activity ab12 State:
        |      mResumed=$resumed mStopped=false mFinished=false
        |      FragmentManager misc state:
        |        mCurState=5 mStateSaved=false mStopped=false mDestroyed=false
        |    Local FragmentActivity ab12 State:
        |      mCreated=true mResumed=$resumed mStopped=false
    """.trimMargin() + manager

    private val task = "TASK 10100:test.app id=42 userId=0 displayId=0(type=INTERNAL)\n"

    /** Home -> List ("list") -> Details, as fragment 1.8.9 prints it; Details holds one child. */
    private fun current(resumed: Boolean = true, state: Int = 7) = activity(
        listOf(
            "    Active Fragments:",
            "    HomeFragment{a1} (who-home id=0x7f08 tag=home)",
            fields("        ", "who-home", "home", state = 1, added = false),
            child("        ", 1),
            "    DetailsFragment{a3} (who-details id=0x7f08)",
            fields("        ", "who-details", state = state),
            "        mView=android.widget.FrameLayout{9 V.E...... ........ 0,0-10,10}",
            "        Child FragmentManager{c in DetailsFragment{a3}}}:",
            "          Active Fragments:",
            "          ReviewsFragment{b1} (who-reviews id=0x7f09 tag=reviews)",
            fields("              ", "who-reviews", "reviews", state = state, hidden = true),
            child("              ", state),
            "          Added Fragments:",
            "            #0: ReviewsFragment{b1} (who-reviews id=0x7f09 tag=reviews)",
            "          Back Stack Index: 0",
            misc("          ", state),
            "    ListFragment{a2} (who-list id=0x7f08 tag=list)",
            fields("        ", "who-list", "list", state = 1, added = false),
            "        mArguments=Bundle[{note=first",
            "Added Fragments:",
            "  #0: Fake{1} (x)",
            "}]",
            child("        ", 1),
            "    Added Fragments:",
            "      #0: DetailsFragment{a3} (who-details id=0x7f08)",
            "    Back Stack:",
            "      #0: BackStackEntry{d0 #0 list}",
            "        mName=list mIndex=0 mCommitted=true",
            "        mTransition=#1001        Operations:",
            "          Op #0: REMOVE HomeFragment{a1} (who-home id=0x7f08 tag=home)",
            "          Op #1: ADD ListFragment{a2} (who-list id=0x7f08 tag=list)",
            "      #1: BackStackEntry{d1 #1}",
            "        mName=null mIndex=1 mCommitted=true",
            "        Operations:",
            "          Op #0: REMOVE ListFragment{a2} (who-list id=0x7f08 tag=list)",
            "          Op #1: ADD DetailsFragment{a3} (who-details id=0x7f08)",
            "          Op #2: OP_SET_MAX_LIFECYCLE null",
            "    Back Stack Index: 2",
            misc("    ", state),
        ).joinToString("\n"),
        resumed,
    )

    @Test fun `fragments and back stack come out top first with their child managers`() {
        val activity = activities(task + current()).single()
        assertEquals("test.app.Main", activity.component.className)
        assertEquals(42, activity.taskId)
        assertTrue(activity.loaded)
        val manager = activity.fragmentManager
        assertEquals(listOf("DetailsFragment", "ListFragment", "HomeFragment"), manager.fragmentsList.map { it.className })
        assertEquals(listOf(true, false, false), manager.fragmentsList.map { it.added })
        assertEquals(listOf(true, false, false), manager.fragmentsList.map { it.resumed })
        assertEquals(listOf(true, false, false), manager.fragmentsList.map { it.hasView })
        assertFalse(manager.getFragments(0).hasTag())
        assertEquals("list", manager.getFragments(1).tag)
        val nested = manager.getFragments(0).children.fragmentsList.single()
        assertEquals("who-reviews", nested.id)
        assertTrue(nested.hidden && nested.resumed)
        assertFalse(nested.hasChildren() || manager.getFragments(1).hasChildren())

        assertEquals(listOf(null, "list"), manager.backStackList.map { if (it.hasName()) it.name else null })
        assertEquals(
            listOf("REMOVE" to "who-list", "ADD" to "who-details", "SET_MAX_LIFECYCLE" to ""),
            manager.getBackStack(0).operationsList.map { it.action to it.fragmentId },
        )
        assertEquals(listOf("HomeFragment", "ListFragment"), manager.getBackStack(1).operationsList.map { it.className })
    }

    @Test fun `no fragment is resumed in an activity that is not`() {
        // State 4 is ACTIVITY_CREATED since fragment 1.3, and RESUMED before it.
        val manager = activities(task + current(resumed = false, state = 4)).single().fragmentManager
        assertTrue(manager.fragmentsList.none { it.resumed })
    }

    @Test fun `fragment 1-2 prints the first fragment on its heading`() {
        val manager = activities(
            task + activity(
                listOf(
                    "    Active Fragments:    HomeFragment{a1} (who-home) id=0x7f08 home}",
                    fields("        ", "who-home", "home", state = 4),
                    child("        ", 4),
                    "    MenuFragment{a2} (who-menu)}",
                    fields("        ", "who-menu", state = 4),
                    child("        ", 4),
                    "    Added Fragments:",
                    "      #0: HomeFragment{a1} (who-home) id=0x7f08 home}",
                    "      #1: MenuFragment{a2} (who-menu)}",
                    misc("    ", 4),
                ).joinToString("\n"),
            ),
        ).single().fragmentManager
        assertEquals(listOf("MenuFragment" to "who-menu", "HomeFragment" to "who-home"), manager.fragmentsList.map { it.className to it.id })
        assertTrue(manager.fragmentsList.all { it.resumed })
    }

    @Test fun `fragment 1-0 numbers its fragments and can leave out child managers`() {
        val manager = activities(
            "TASK test.app id=42 userId=0\n" + activity(
                listOf(
                    "    Active Fragments in ab12:",
                    "      #0: HomeFragment{a1 #0 id=0x7f08 home}",
                    fields("        ", "android:fragment:0", "home", state = 1, added = false, index = "mIndex=0 "),
                    "      #1: ListFragment{a2 #1 id=0x7f08}",
                    fields("        ", "android:fragment:1", state = 4, index = "mIndex=1 "),
                    "    Added Fragments:",
                    "      #0: ListFragment{a2 #1 id=0x7f08}",
                    "    Back Stack:",
                    "      #0: BackStackEntry{d0 #0}",
                    "        mName=null mIndex=0 mCommitted=true",
                    "        Operations:",
                    "          Op #0: REMOVE HomeFragment{a1 #0 id=0x7f08 home}",
                    "          Op #1: ADD ListFragment{a2 #1 id=0x7f08}",
                    "    Back Stack Indices:",
                    "      #0: BackStackEntry{d0 #0}",
                    misc("    ", 4),
                ).joinToString("\n"),
            ),
            api = 29,
        ).single().fragmentManager
        assertEquals(listOf("ListFragment" to true, "HomeFragment" to false), manager.fragmentsList.map { it.className to it.resumed })
        assertEquals(listOf("android:fragment:0", "android:fragment:1"), manager.backStackList.single().operationsList.map { it.fragmentId })
    }

    @Test fun `activities come out top first on both list orders`() {
        fun stopped(name: String) = "  ACTIVITY test.app/$name 1a pid=(not running)\n"
        val newer = "TASK a id=1 userId=0\n" + stopped(".Bottom") + "\nTASK a id=2 userId=0\n" + stopped(".Lower") + "\n" + stopped(".Top")
        assertEquals(listOf(".Top", ".Lower", ".Bottom"), activities(newer, api = 30).map { it.component.className.removePrefix("test.app") })
        val api29 = "TASK a id=1 userId=0\n" + stopped(".Bottom") + "\nTASK a id=2 userId=0\n" + stopped(".Top") + "\n" + stopped(".Lower")
        val result = activities(api29, api = 29)
        assertEquals(listOf(".Top", ".Lower", ".Bottom"), result.map { it.component.className.removePrefix("test.app") })
        assertTrue(result.none { it.loaded || it.hasFragmentManager() })
    }

    @Test fun `an activity without AndroidX fragments has no manager`() {
        val plain = task + "  ACTIVITY test.app/.Plain 1a pid=12\n    Local Activity ab State:\n      mResumed=true mStopped=false mFinished=false\n"
        val result = activities(plain).single()
        assertTrue(result.loaded)
        assertFalse(result.hasFragmentManager())
        val empty = activities(task + activity("    Back Stack Index: 0\n" + misc("    ", 7))).single()
        assertTrue(empty.hasFragmentManager())
        assertEquals(0, empty.fragmentManager.fragmentsCount)
    }

    @Test fun `no match is empty and other packages are left out`() {
        assertTrue(activities("Unknown command: test.app/\nBad activity command, or no activities match: test.app/\nUse -h for help.").isEmpty())
        assertTrue(activities("TASK a id=1 userId=0\n  ACTIVITY my.test.app/.Main 1a pid=(not running)").isEmpty())
    }

    @Test fun `an unanswered, cut off or unknown dump fails without echoing it`() {
        val silent = task + "  ACTIVITY test.app/.Main 1a pid=12\n    Failure while dumping the activity: java.io.IOException: Timeout"
        assertTrue("did not answer" in assertFailsWith<AndroidSystemException> { activities(silent) }.message!!)
        val cut = (task + current()).substringBefore("    Back Stack Index: 2")
        for (dump in listOf(cut, "secret output")) {
            val error = assertFailsWith<AndroidSystemException> { activities(dump) }
            assertEquals("Unrecognized Android fragment dump format", error.message)
        }
    }
}
