package io.github.noamcohen48.tap.daemon.appmap

import io.github.noamcohen48.tap.api.v1.AppMap
import io.github.noamcohen48.tap.api.v1.CrawlReport
import io.github.noamcohen48.tap.api.v1.EditMapRequest
import io.github.noamcohen48.tap.api.v1.HideScreen
import io.github.noamcohen48.tap.api.v1.HideState
import io.github.noamcohen48.tap.api.v1.InputOutcome
import io.github.noamcohen48.tap.api.v1.LearnedApp
import io.github.noamcohen48.tap.api.v1.LoggedEvent
import io.github.noamcohen48.tap.api.v1.MapAction
import io.github.noamcohen48.tap.api.v1.MergeScreens
import io.github.noamcohen48.tap.api.v1.MergeStates
import io.github.noamcohen48.tap.api.v1.RenameScreen
import io.github.noamcohen48.tap.api.v1.SetLearningRequest
import io.github.noamcohen48.tap.api.v1.UnopenedControl
import io.github.noamcohen48.tap.protocol.Commands
import io.github.noamcohen48.tap.protocol.Selectors
import kotlinx.coroutines.runBlocking
import java.nio.file.Files
import kotlin.io.path.createTempDirectory
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the daemon adds to the maps of the apps that are learned, and what it leaves out again. */
class LearnedMapsTest : KeptSessions() {
    private val state = createTempDirectory("learned")
    private val root = state.resolve("app-maps")
    private val logged = mutableListOf<String>()
    private var now = 10_000L

    @AfterTest
    fun delete() {
        state.toFile().deleteRecursively()
    }

    private fun store(
        maxLearned: Int = SavedMaps.MAX_LEARNED,
        maxLanes: Int = 2000,
        free: () -> Long = { Long.MAX_VALUE },
    ) = SavedMaps(root, reader, content::get, pictures::get, maxLearned = maxLearned, maxLearnedLanes = maxLanes, freeBytes = { free() }, now = { now })

    private fun learner(maps: SavedMaps = store()) =
        AppLearner(LearnedApps(state.resolve("learning.pb"), logged::add), maps, { since -> sessions.filterValues { it.last().receivedAtMs >= since }.keys.toList() }, logged::add) { now }

    private suspend fun AppLearner.on(set: SetLearningRequest.Builder.() -> Unit = {}): LearnedApp =
        assertNotNull(set(SetLearningRequest.newBuilder().setPackageName(APP).setOn(true).apply(set).build()))

    private suspend fun AppLearner.off() = assertNull(set(SetLearningRequest.newBuilder().setPackageName(APP).build()))

    private fun shopping(
        id: String,
        version: String = "1.2",
        startMs: Long = now,
    ) = Session(id, version = version, startMs = startMs).apply {
        learned = listOf(APP)
        call(app(1, "launch"))
        step(tap(2), page("Home"))
        step(tap(3), page("Cart"))
        step(null, page("Paid"))
        now = maxOf(now, nowMs)
    }

    private fun AppMap.names() = screensList.map { it.name }

    private fun AppMap.path(lane: Int = 0) =
        screensList.associate { it.id to it.name }.let { names -> lanesList[lane].visitsList.map { (if (it.afterCut) "/" else "") + names[it.screenId] } }

    private fun pictureFiles(map: String = APP) = Files.list(root.resolve("$map/pictures")).use { it.count().toInt() }

    @Test
    fun `sessions of a learned app are added once, each with what is new`() =
        runBlocking<Unit> {
            val maps = store()
            val learner = learner(maps)
            learner.pass()
            shopping("before")
            learner.pass()
            assertEquals(emptyList(), maps.list())

            learner.on()
            learner.pass()
            assertEquals(emptyList(), maps.list(), "what was done before it was switched on is not learned")
            now += 1000
            shopping("one")
            learner.pass()
            learner.pass()
            val one = maps.map(APP)
            assertEquals(listOf("one-device"), one.lanesList.map { it.id })
            assertTrue(one.lanesList.single().learned)
            assertEquals(reader.map(of("one"), APP).screensList, one.screensList)
            assertEquals(3, pictureFiles())

            now += 10 * 60_000
            shopping("two").step(tap(9), page("Help"))
            now += 100
            learner.pass()
            val two = maps.map(APP)
            assertEquals(listOf("Home", "Cart", "Paid", "Help"), two.names())
            assertEquals(2, two.arrowsList.first { it.fromScreenId == "s1" }.passagesCount)
            assertEquals(4, pictureFiles(), "of what the map had no picture of")
            val app = learner.list().single()
            assertEquals(listOf(7, 0), listOf(app.visits, app.stopped.length))
            assertEquals(now, app.lastAddedAtMs)
        }

    @Test
    fun `what a stopped daemon did not add yet is added by the next one`() =
        runBlocking<Unit> {
            learner().on()
            now += 5
            val session = shopping("one")
            learner().pass()
            session.step(tap(4), page("Receipt"))
            now = session.nowMs
            val maps = store()
            learner(maps).pass()
            assertEquals(listOf("Home", "Cart", "Paid", "Receipt"), maps.map(APP).path())
            learner(maps).off()
            session.step(tap(5), page("Help"))
            learner(maps).pass()
            assertEquals(4, maps.map(APP).screensCount)
            assertEquals(emptyList(), learner(maps).list())
        }

    @Test
    fun `a path that was not learned for a while is not joined over the gap`() =
        runBlocking<Unit> {
            val maps = store()
            val learner = learner(maps)
            learner.on()
            val session = shopping("one")
            learner.pass()
            learner.off()
            session.learned = emptyList()
            session.step(tap(5), page("Secret"))
            now = session.nowMs + 1
            learner.on()
            session.learned = listOf(APP)
            session.nowMs = now
            session.step(tap(6), page("Home"))
            session.step(tap(7), page("Help"))
            now = session.nowMs
            learner.pass()
            val map = maps.map(APP)
            assertEquals(listOf("Home", "Cart", "Paid", "/Home", "Help"), map.path())
            assertFalse(map.arrowsList.any { it.fromScreenId == "s3" }, map.toString())
        }

    @Test
    fun `other apps, other readers' screens and pictures nobody wants stay out`() =
        runBlocking<Unit> {
            val maps = store()
            val learner = learner(maps)
            learner.on { pictures = false }
            Session("private", startMs = now).step(tap(1), page("Diary"))
            Session("elsewhere", startMs = now).apply { learned = listOf(APP) }.step(tap(1), screen { window(packageName = "com.browser") { node("TextView", text = "x") } })
            learner.pass()
            assertEquals(emptyList(), maps.list())
            shopping("one")
            learner.pass()
            assertEquals(listOf("Home", "Cart", "Paid"), maps.map(APP).names())
            assertEquals(0, pictureFiles())
        }

    @Test
    fun `a path somebody adds by hand is kept whole from then on`() =
        runBlocking<Unit> {
            val maps = store()
            learner(maps).run {
                on()
                shopping("one")
                pass()
            }
            assertEquals(0, maps.add(APP, of("one"), APP).second)
            assertFalse(maps.map(APP).lanesList.single().learned)
            assertEquals(0, maps.learnedVisits(APP))
            shopping("two")
            maps.add(APP, of("two"), APP, CrawlReport.getDefaultInstance())
            learner(maps).pass()
            assertEquals(listOf(false to false, false to true), maps.map(APP).lanesList.map { it.learned to it.crawled })
        }

    @Test
    fun `an exported map says which paths were learned`() =
        runBlocking<Unit> {
            val maps = store()
            learner(maps).run {
                on()
                shopping("one")
                pass()
            }
            maps.add(APP, of(shopping("two").id), APP)
            val file = state.resolve("copy.tapmap")
            maps.export(APP) { Files.copy(it, file) }
            maps.import("copy", file)
            assertEquals(listOf(true, false), maps.map("copy").lanesList.map { it.learned })
            assertEquals(maps.map(APP), maps.map("copy").toBuilder().setName(APP).build())
        }

    @Test
    fun `learning that cannot go on says why, and goes on by itself`() =
        runBlocking<Unit> {
            var free = Long.MAX_VALUE
            val maps = store(free = { free })
            val learner = learner(maps)
            learner.on()
            shopping("one")
            free = 0
            learner.pass()
            learner.pass()
            val stopped = learner.list().single().stopped
            assertTrue(stopped.isNotEmpty())
            assertEquals(1, logged.count { stopped in it }, logged.toString())
            assertEquals(emptyMap(), learner.apps.active(), "nothing is captured for it")
            assertEquals(mapOf(APP to true), learner(maps).run { learnerAfter { free = Long.MAX_VALUE } })
            assertEquals(3, maps.map(APP).screensCount)
        }

    private suspend fun AppLearner.learnerAfter(change: () -> Unit): Map<String, Boolean> {
        change()
        pass()
        return apps.active()
    }

    @Test
    fun `the app is captured as it was switched on last`() =
        runBlocking<Unit> {
            val learner = learner()
            assertEquals(emptyMap(), learner.apps.active())
            learner.on { pictures = false }
            assertEquals(mapOf(APP to false), learner.apps.active())
            learner.on()
            assertEquals(mapOf(APP to true), learner.apps.active())
            assertEquals(1, learner.list().size)
        }

    @Test
    fun `an app is learned into one map, and a map is of one app`() =
        runBlocking<Unit> {
            val maps = store()
            val learner = learner(maps)
            shopping("one")
            maps.add("shop", of("one"), APP)
            val since = learner.on().sinceMs
            now += 50
            assertEquals(since, learner.on { pictures = false }.sinceMs)
            assertEquals(now, learner.on { mapName = "shop" }.sinceMs)
            assertEquals("shop", learner.on().mapName, "without a name it stays where it is learned")
            for (map in listOf("shop", "other")) {
                val other = SetLearningRequest.newBuilder().setPackageName("com.other").setOn(true).setMapName(map).build()
                if (map == "other") learner.on { mapName = "other" }
                assertEquals(SavedMapException.Problem.NOT_APPLICABLE, assertFailsWith<SavedMapException> { learner.set(other) }.problem)
            }
            assertFailsWith<IllegalArgumentException> { learner.set(SetLearningRequest.newBuilder().setOn(true).build()) }
            assertFailsWith<IllegalArgumentException> { learner.on { mapName = "../up" } }
            learner.forgetMap("other")
            assertEquals(emptyList(), learner.list())
        }

    @Test
    fun `what the client kept after an input shows on a learned map, but not after a step without a screen`() =
        runBlocking<Unit> {
            val learner = learner(store())
            learner.on()
            Session("one", startMs = now).apply {
                learned = listOf(APP)
                step(tapOn(1, "save"), shop[0])
                learned = emptyList()
                after(1, refusal(0, "Too long"))
                learned = listOf(APP)
                step(tapOn(2, "send"), shop[0])
                // Its own step was lost: it does not say what "send" did.
                after(3, refusal(0, "Lost"))
                call(tapOn(3, "find"))
                step(null, shop[0])
                now = nowMs
            }
            learner.pass()
            val state = store().map(APP).screensList.single().statesList.single()
            assertEquals("Too long", state.getSigns(0).text)
            assertTrue("save" in state.getCauses(0).action.target)
            store().picture(APP, state.evidenceId)
        }

    @Test
    fun `a gap in what was learned is no reason for a state`() =
        runBlocking<Unit> {
            val learner = learner(store())
            learner.on()
            val session = Session("one", startMs = now)
            session.learned = listOf(APP)
            session.step(tapOn(1, "send"), shop[0])
            now = session.nowMs
            learner.pass()
            learner.off()
            session.step(tapOn(2, "send"), shop[1])
            now = session.nowMs
            learner.on()
            session.step(tapOn(3, "send"), answer(0, "Refused"))
            session.step(null, answer(0, "Sent"))
            now = session.nowMs
            learner.pass()
            val states = store().map(APP).screensList.flatMap { it.statesList }
            assertEquals(listOf("Sent"), states.map { it.getSigns(0).text })
        }

    // ---- what is left out when there is too much of it -----------------------------------------

    private fun tapOn(
        seq: Long,
        control: String,
        outcome: InputOutcome = InputOutcome.INPUT_OUTCOME_COMPLETED,
    ): LoggedEvent = tap(seq, outcome).toBuilder().setCommand(Commands.tap(Selectors.resource("$APP:id/$control"))).build()

    private val shop = List(12) { index -> page(('A' + index) + "page") } + dialog("Leave?", "Yes", "No") + page("Apage") { node("View", "banner") }
    /** A page of the shop that says [status] on top of what it always does. */
    private fun answer(
        at: Int,
        status: String,
        where: String = "status",
    ) = page(('A' + at) + "page") { node("TextView", where, text = status, bounds = bounds(0, 1200, 1000, 1300)) }

    /** A page of the shop with a field that has an [error]. */
    private fun refusal(
        at: Int,
        error: String,
    ) = page(('A' + at) + "page") { node("EditText", "code", hint = "Code", bounds = bounds(0, 1200, 1000, 1300), error = error) }

    private val browser = screen { window(packageName = "com.browser") { node("TextView", text = "x") } }

    /** Somebody who wanders through the app: mostly the usual ways, one time in [usual] any other. */
    private fun wander(
        id: String,
        random: Random,
        version: Int,
        steps: Int = 25,
        usual: Int = 8,
        answers: Boolean = false,
        startMs: Long = now,
    ) = Session(id, version = "1.$version", startMs = startMs).apply {
        learned = listOf(APP)
        var seq = 1L
        call(app(seq++, "launch").toBuilder().setAtEpochMs(startMs).build())
        var at = 0
        repeat(steps) {
            val to = if (random.nextInt(usual) == 0) random.nextInt(shop.size) else (at + random.nextInt(3)) % shop.size
            val outcome = if (random.nextInt(15) == 0) InputOutcome.INPUT_OUTCOME_UNKNOWN else InputOutcome.INPUT_OUTCOME_COMPLETED
            step(tapOn(seq++, if (random.nextInt(10) == 0) "rare$to" else "to$to", outcome), shop[at])
            when (random.nextInt(30)) {
                0 -> step(tapOn(seq++, "x"), browser)
                1 -> call(app(seq++, "launch"))
                // A step without a screen: the path is broken here.
                2 -> call(tapOn(seq++, "lost"))
            }
            at = to
            // It stays where it is and says something, for a moment or until the next step; what it finds is data.
            if (answers && at < 3) {
                when (random.nextInt(6)) {
                    0 -> {
                        step(tapOn(seq++, "send"), shop[at])
                        step(tapOn(seq++, "to$at"), answer(at, if (random.nextBoolean()) "Sent" else "Refused"))
                    }

                    1 -> {
                        step(tapOn(seq, "save"), shop[at])
                        after(seq++, refusal(at, "Too long"))
                    }

                    2 -> {
                        step(tapOn(seq++, "find"), shop[at])
                        step(tapOn(seq++, "to$at"), answer(at, "Found " + List(6) { 'a' + random.nextInt(26) }.joinToString(""), "result"))
                    }
                }
            }
        }
        step(null, shop[at])
        now = maxOf(now, nowMs)
    }

    /** What was done, on which screen of which look, and what it led to: nothing else may be on a map. */
    private data class Told(
        val from: String,
        val to: String,
        val action: MapAction,
        val through: String,
    )

    private fun AppMap.told() = arrowsList.mapTo(HashSet()) { Told(it.fromScreenId, it.toScreenId, it.action, it.throughPackage) }

    /** The ways between two screens, each with whether it is sure. */
    private fun AppMap.ways() =
        arrowsList
            .groupBy { Triple(it.fromScreenId, it.toScreenId, it.throughPackage) }
            .mapValues { (_, arrows) -> arrows.any { arrow -> arrow.passagesList.any { !it.uncertain } } }

    private fun AppMap.looks() = screensList.associate { screen -> screen.id to screen.looksList.map { it.look }.toSet() }

    private fun AppMap.exits() = screensList.associate { screen -> screen.id to screen.exitsList.map { it.packageName }.toSet() }

    private fun AppMap.states() = screensList.flatMapTo(HashSet()) { screen -> screen.statesList.map { listOf(screen.id, it.signsList.map { sign -> sign.text }, it.hidden) } }

    /** Of each passage, what was done on the screen before it. */
    private fun AppMap.runUps(): Map<Pair<String, Long>, List<MapAction>> {
        val runUps = HashMap<Pair<String, Long>, List<MapAction>>()
        for (arrow in arrowsList.filter { it.fromScreenId.isNotEmpty() }) {
            for (passage in arrow.passagesList) {
                val single = toBuilder().clearArrows().addArrows(arrow.toBuilder().clearPassages().addPassages(passage)).build()
                val step = MapWays(single).find(arrow.fromScreenId, arrow.toScreenId).stepsList.single()
                runUps[passage.laneId to passage.callSeq] = step.beforeList
            }
        }
        return runUps
    }

    @Test
    fun `a map that is full loses no screen, way, state, exit or correction, and gains none`() =
        runBlocking<Unit> {
            for (seed in 1..12) {
                val random = Random(seed)
                val ids = (1..14).map { wander("seed$seed-$it", random, version = it / 4, answers = true).id }
                val whole = store(maxLearned = 100_000)
                val name = "seed$seed"
                // One of them is somebody's own.
                whole.add(name, of(ids[5]), APP)
                whole.learn(name, APP, ids, 0, 0, pictures = true)
                val screens = whole.map(name).screensList.map { it.id }

                suspend fun edit(set: EditMapRequest.Builder.() -> Unit) = whole.edit(EditMapRequest.newBuilder().setMapName(name).apply(set).build())
                edit { setMerge(MergeScreens.newBuilder().addScreenIds(screens[2]).addScreenIds(screens[5])) }
                edit { setRename(RenameScreen.newBuilder().setScreenId(screens[3]).setName("Mine")) }
                edit { setHide(HideScreen.newBuilder().setScreenId(screens[4])) }
                val states = whole.map(name).screensList.flatMap { screen -> screen.statesList.map { screen to it } }
                val two = states.groupBy({ it.first.id }, { it.second.id }).values.first { it.size > 1 }.take(2)
                edit { setMergeStates(MergeStates.newBuilder().addAllStateIds(two)) }
                edit { setHideState(HideState.newBuilder().setStateId(states.last().second.id)) }
                val before = whole.map(name)

                val tight = store(maxLearned = 260)
                tight.makeRoom(name)
                val after = tight.map(name)
                val label = "seed $seed"
                assertTrue(tight.learnedVisits(name) in 100..260, "$label: ${tight.learnedVisits(name)}")
                assertEquals(after.lanesList.filter { it.learned }.sumOf { it.visitsCount }, tight.learnedVisits(name), label)
                assertEquals(before.looks(), after.looks(), label)
                assertEquals(before.exits(), after.exits(), label)
                assertEquals(before.ways(), after.ways(), label)
                assertEquals(before.states(), after.states(), label)
                assertTrue(before.states().size > 6, label)
                for (state in after.screensList.flatMap { it.statesList }) assertTrue(runCatching { tight.picture(name, state.evidenceId) }.isSuccess, "$label: no picture of ${state.id}")
                assertEquals(before.screensList.map { it.hidden }, after.screensList.map { it.hidden }, label)
                assertEquals("Mine", after.screensList.single { it.id == screens[3] }.name, label)
                assertEquals(emptySet(), after.told() - before.told(), label)
                assertEquals(before.lanesList.single { !it.learned }.visitsList, after.lanesList.single { !it.learned }.visitsList, label)
                val runUps = before.runUps()
                for ((passage, actions) in after.runUps()) {
                    assertEquals(runUps.getValue(passage), actions, "$label: a way that is told is told whole")
                }
                val broken = before.issuesList.map { it.sourceId }.toSet()
                assertTrue(after.issuesList.all { it.sourceId in broken }, "$label: what was left out is not reported as missing")
                // The newest version that shows a look still shows it.
                fun newest(map: AppMap) =
                    map.lanesList
                        .flatMap { lane -> lane.visitsList.map { (it.screenId to it.look) to lane.appVersion.code } }
                        .groupBy({ it.first }, { it.second })
                        .mapValues { it.value.max() }
                assertEquals(newest(before), newest(after), label)
                before.lanesList.flatMap { it.visitsList }.map { it.screenId to it.look }.toSet().forEach { (screen, look) ->
                    val shown = after.lanesList.flatMap { it.visitsList }.filter { it.screenId == screen && it.look == look }
                    assertTrue(shown.any { runCatching { tight.picture(name, it.evidenceId) }.isSuccess }, "$label: no picture of $screen")
                }

                // History still has all of it: what was left out does not come back, and what is new does.
                val left = ids.filter { id -> after.lanesList.any { it.id == "$id-device" } }
                assertEquals(0, tight.learn(name, APP, left, 0, 0, pictures = true), label)
                assertEquals(after, tight.map(name), label)
                val last = Session(left.last(), version = "1.3", startMs = now)
                last.learned = listOf(APP)
                last.step(tapOn(900, "to0"), shop[3])
                last.step(null, page("New$seed"))
                now = last.nowMs
                assertEquals(2, tight.learn(name, APP, left, 0, 0, pictures = true), label)
                assertEquals(after.screensCount + 1, tight.map(name).screensCount, label)
                sessions.clear()
            }
        }

    @Test
    fun `sessions that come one after the other keep a map at its size`() =
        runBlocking<Unit> {
            val maps = store(maxLearned = 800, maxLanes = 60)
            val learner = learner(maps)
            learner.on()
            val random = Random(7)
            val said = HashSet<String>()
            repeat(100) {
                wander("s$it", random, version = it / 20, usual = 60, answers = true)
                learner.pass()
                now += 60_000
                val map = maps.map(APP)
                assertEquals("", learner.list().single().stopped, "after $it")
                val size = map.lanesList.sumOf { lane -> lane.visitsCount } to map.lanesCount
                assertTrue(size.first <= 800 && size.second <= 60, "after $it: $size")
                val screens = map.screensList.map { it.id }.toSet()
                assertTrue(screens.containsAll(said), "after $it: ${said - screens}")
                said += screens
            }
            assertEquals(maps.map(APP), store().map(APP))
            assertTrue(pictureFiles() < 120, "${pictureFiles()} pictures")
        }

    @Test
    fun `a map that only has what nothing else shows is full`() =
        runBlocking<Unit> {
            val maps = store(maxLearned = 10)
            val learner = learner(maps)
            learner.on()
            Session("long", startMs = now).apply {
                learned = listOf(APP)
                repeat(20) { step(tap(it + 1L), page("Page${'a' + it}")) }
                now = nowMs
            }
            learner.pass()
            val app = learner.list().single()
            assertEquals(20, app.visits)
            assertTrue("full" in app.stopped, app.toString())
            assertEquals(20, maps.map(APP).screensCount)
            // Once its owner made room it goes on.
            val roomy = learner(store(maxLearned = 100))
            roomy.pass()
            assertEquals("", roomy.list().single().stopped)
        }

    @Test
    fun `what a crawl left and somebody opened since stays opened`() =
        runBlocking<Unit> {
            val maps = store(maxLearned = 300)
            val crawl = wander("crawl", Random(1), version = 1, steps = 20)
            val first = reader.map(of(crawl.id), APP).lanesList.single().visitsList.first()
            val left = UnopenedControl.newBuilder().setEvidenceId(first.evidenceId).setControl("only once")
            maps.add(APP, of(crawl.id), APP, CrawlReport.newBuilder().addUnopened(left).build())
            now += 1000
            Session("person", startMs = now).apply {
                learned = listOf(APP)
                call(app(1, "launch").toBuilder().setAtEpochMs(now).build())
                val shown = page("Apage", target = bounds(5, 5, 6, 6)) { node("Button", "once", text = "Only once", bounds = bounds(5, 5, 6, 6), click = true) }
                step(tapOn(2, "once"), shown)
                step(null, shop[1])
                now = nowMs
            }
            val ids = listOf("person") + (1..20).map { wander("later$it", Random(it), version = 1).id }
            maps.learn(APP, APP, ids, 0, 0, pictures = true)
            val before = maps.map(APP).screensList.sumOf { it.unopenedCount }
            maps.makeRoom(APP)
            assertTrue(maps.learnedVisits(APP) <= 300)
            assertEquals(before, maps.map(APP).screensList.sumOf { it.unopenedCount })
        }
}
