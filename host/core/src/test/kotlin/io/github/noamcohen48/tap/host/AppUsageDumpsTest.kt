package io.github.noamcohen48.tap.host

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** "Captured" samples come from an API 34 emulator unless they name another; "synthetic" ones follow the AOSP printers. */
class AppUsageDumpsTest {
    private val uid = 10201

    @Test fun `durations keep minutes and milliseconds apart`() {
        assertEquals(0, AppUsageDumps.millis("0"))
        assertEquals(1_136, AppUsageDumps.millis("-1s136ms"))
        assertEquals(5, AppUsageDumps.millis("+5ms"))
        assertEquals(300_000, AppUsageDumps.millis("+5m0s0ms"))
        assertEquals(24_855L * 86_400_000 + 3 * 3_600_000 + 14 * 60_000 + 7_806, AppUsageDumps.millis("+24855d3h14m7s806ms"))
        assertEquals(null, AppUsageDumps.millis("+"))
        assertEquals(null, AppUsageDumps.millis("soon"))
    }

    private fun power(vararg locks: String, size: Int = locks.size) =
        "POWER MANAGER (dumpsys power)\n\nWake Locks: size=$size\n${locks.joinToString("") { "  $it\n" }}\nSuspend Blockers: size=0\n"

    @Test fun `wake locks name the holder and the app it works for`() {
        // The first line is captured; the others are synthetic, from PowerManagerService.WakeLock.
        val dump = power(
            "PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-1s136ms (uid=1041)",
            "PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-2s0ms LONG (uid=1041 ws=WorkSource{10201 test.app})",
            "PARTIAL_WAKE_LOCK              '*job*/it's (uid=1)' ACQ=-3s0ms (uid=1000 pid=9 ws=WorkSource{chains=WorkChain{(10201, test.app), (1000, android)}})",
            "PARTIAL_WAKE_LOCK              'relay' ACQ=-3s0ms (uid=1000 pid=9 ws=WorkSource{chains=WorkChain{(1000, android), (10201, test.app)}})",
            "SCREEN_BRIGHT_WAKE_LOCK        'test:screen' ON_AFTER_RELEASE DISABLED ACQ=-1m0s5ms (uid=10201 pid=77)",
            "PARTIAL_WAKE_LOCK              'neighbour' ACQ=-1s0ms (uid=102011 pid=78 ws=WorkSource{102012 a, 110201 b})",
        )
        val locks = AppUsageDumps.wakeLocks(dump, uid)
        assertEquals(listOf("AudioMix", "*job*/it's (uid=1)", "test:screen"), locks.map { it.tag })
        assertEquals(listOf(true, true, false), locks.map { it.onBehalf })
        assertEquals(listOf(2_000L, 3_000L, 60_005L), locks.map { it.heldMs })
        assertEquals(listOf(false, false, true), locks.map { it.disabled })
        assertEquals("SCREEN_BRIGHT_WAKE_LOCK", locks.last().level)
        assertEquals(emptyList(), AppUsageDumps.wakeLocks(power(), uid))
    }

    @Test fun `an unreadable wake lock section fails without its content`() {
        listOf("", power("secret entry"), power("PARTIAL_WAKE_LOCK 'a' ACQ=-1s0ms (uid=1)", size = 2)).forEach {
            val error = assertFailsWith<AndroidSystemException> { AppUsageDumps.wakeLocks(it, uid) }
            assertFalse("secret" in error.message.orEmpty())
        }
    }

    private fun audio(focus: String = "", players: String = "", recorders: String = "") =
        "\nAudio Focus stack entries (last is top of stack):\n$focus\n\nNo external focus policy\n\n" +
            "PlaybackActivityMonitor dump time: 12:38:15 AM\n\n  playback listeners:\n\n  players:\n$players\n\n" +
            "  ducked players piids:\n\nRecordActivityMonitor dump time: 12:38:15 AM\n$recorders\n\n" +
            "Events log: recording activity received by AudioService\n"

    @Test fun `audio players are read in the layouts of API 29 and later`() {
        // The two AudioPlaybackConfiguration idle lines are captured; the rest is synthetic.
        val dump = audio(
            players = """
                |(not logged)  AudioPlaybackConfiguration piid:239 deviceId:0 type:android.media.SoundPool u/pid:1000/558 state:idle attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION content=CONTENT_TYPE_SONIFICATION flags=0x800 tags= bundle=null sessionId:0 mutedState:none
                |  AudioPlaybackConfiguration piid:247 deviceId:0 type:android.media.SoundPool u/pid:10201/765 state:idle attr:AudioAttributes: usage=USAGE_ASSISTANCE_SONIFICATION content=CONTENT_TYPE_SONIFICATION flags=0x800 tags= bundle=null sessionId:0 mutedState:none
                |  AudioPlaybackConfiguration piid:7 type:AAudio u/pid:10201/765 state:started attr:AudioAttributes: usage=USAGE_MEDIA content=CONTENT_TYPE_MUSIC flags=0x0 tags= bundle=null
                |  ID:15 -- type:android.media.MediaPlayer -- u/pid:10201/766 -- state:paused -- attr:AudioAttributes: usage=USAGE_GAME content=CONTENT_TYPE_MUSIC flags=0x0 tags= bundle=null
            """.trimMargin(),
        )
        val players = AppUsageDumps.audio(dump, uid).players
        assertEquals(listOf("android.media.SoundPool", "AAudio", "android.media.MediaPlayer"), players.map { it.type })
        assertEquals(listOf("idle", "started", "paused"), players.map { it.state })
        assertEquals(listOf("USAGE_ASSISTANCE_SONIFICATION", "USAGE_MEDIA", "USAGE_GAME"), players.map { it.usage })
        assertEquals(listOf(765, 765, 766), players.map { it.pid })
    }

    @Test fun `audio focus and recorders belong to their uid`() {
        // Synthetic: FocusRequester.dump and RecordActivityMonitor.RecordingState.dump.
        val dump = audio(
            focus = """
                |  source:android.os.BinderProxy@1 -- pack: test.app -- client: a -- gain: GAIN -- flags:  -- loss: LOSS_TRANSIENT -- notified: true -- uid: 10201 -- attr: AudioAttributes: usage=USAGE_MEDIA -- sdk:34
                |  source:android.os.BinderProxy@2 -- pack: other -- client: b -- gain: GAIN_TRANSIENT -- flags:  -- loss: none -- notified: true -- uid: 10300 -- attr: AudioAttributes: usage=USAGE_ALARM -- sdk:34
                |  source:android.os.BinderProxy@3 -- pack: test.app -- client: c -- gain: GAIN_TRANSIENT_MAY_DUCK -- flags:  -- loss: none -- notified: true -- uid: 10201 -- attr: AudioAttributes: usage=USAGE_MEDIA -- sdk:34
            """.trimMargin(),
            recorders = """
                |  riid 11; active? true
                |    session:9 -- source client=MIC, dev=MIC -- uid:10201 -- patch:4 -- pack:test.app -- format client=1ch 48000Hz, dev=1ch 48000Hz -- silenced:true -- effects client= , dev=
                |  riid 12; active? false
                |    no config
                |  riid 13; active? false
                |    session:10 -- source client=VOICE_RECOGNITION, dev=MIC -- uid:10201 -- patch:4 -- pack:test.app -- format client=1ch 48000Hz, dev=1ch 48000Hz -- silenced:false -- effects client= , dev=
                |  riid 14; active? true
                |    session:11 -- source client=MIC, dev=MIC -- uid:10300 -- patch:4 -- pack:other -- format client=1ch 48000Hz, dev=1ch 48000Hz -- silenced:false -- effects client= , dev=
            """.trimMargin(),
        )
        val result = AppUsageDumps.audio(dump, uid)
        assertEquals(listOf("GAIN", "GAIN_TRANSIENT_MAY_DUCK"), result.focus.map { it.gain })
        assertEquals("LOSS_TRANSIENT", result.focus.first().loss)
        assertFalse(result.focus.last().hasLoss())
        assertEquals(listOf("MIC", "VOICE_RECOGNITION"), result.recorders.map { it.source })
        assertEquals(listOf(true, false), result.recorders.map { it.active })
        assertEquals(listOf(true, false), result.recorders.map { it.silenced })
        assertEquals(AppAudio(emptyList(), emptyList(), emptyList()), AppUsageDumps.audio(audio(), uid))
    }

    @Test fun `unreadable audio fails`() {
        listOf("", audio(players = "  new layout"), audio(recorders = "  new layout"), audio(focus = "  source:x")).forEach {
            assertFailsWith<AndroidSystemException> { AppUsageDumps.audio(it, uid) }
        }
    }

    @Test fun `location requests of current Android keep provider, interval and requester`() {
        // Captured lines, with the app's own, an inactive and a Play services request added.
        val dump = """
            |Location Manager State:
            |  User Info:
            |  Location Providers:
            |    passive provider:
            |      service: registered
            |      listeners:
            |        1000/android[SensorNotificationService]/4BF3699C Request[PASSIVE, minUpdateInterval=+30m0s0ms, minUpdateDistance=100000.0, WorkSource{1000 android}]
            |        10201/test.app/1BF3699C Request[PASSIVE, minUpdateInterval=0, WorkSource{10201 test.app}] (inactive)
            |      last location=null
            |      enabled=true
            |    gps provider [mock]:
            |      service: ProviderRequest[@+1s0ms, HIGH_ACCURACY, WorkSource{10201 test.app}]
            |      listeners:
            |        10201/test.app[feature]/7137CADF {bg, na} (COARSE) Request[@+1s0ms HIGH_ACCURACY, WorkSource{10201 test.app}]
            |        10122/com.google.android.gms[fused_location_provider]/F06646C8 Request[@+24855d3h14m7s806ms BALANCED, minUpdateInterval=0, hiddenFromAppOps, WorkSource{10201 test.app, 10129 other}]
            |      last location=null
            |  Historical Aggregate Location Provider Data:
            |    gps:
            |      10201/test.app: min/max interval = +1s0ms/+1s0ms
            |  GNSS Status Provider:
            |    listeners:
            |      10201/test.app/7137CADF
        """.trimMargin()
        val requests = AppUsageDumps.locations(dump, "test.app", uid)
        assertEquals(listOf("passive", "gps", "gps"), requests.map { it.provider })
        assertEquals(listOf(false, true, true), requests.map { it.active })
        assertEquals(listOf(false, false, true), requests.map { it.onBehalf })
        assertEquals("com.google.android.gms", requests.last().requesterPackage)
        assertFalse(requests.first().hasIntervalMs())
        assertEquals(1_000, requests[1].intervalMs)
        assertFailsWith<AndroidSystemException> {
            AppUsageDumps.locations(dump.replace("Request[@+1s0ms HIGH", "Wish[@+1s0ms HIGH"), "test.app", uid)
        }
        assertFailsWith<AndroidSystemException> { AppUsageDumps.locations("", "test.app", uid) }
    }

    @Test fun `location requests of API 29 and 30 leave activity unknown`() {
        // Synthetic: LocationManagerService.UpdateRecord.toString of Android 10, then 11.
        val api29 = """
            |Current Location Manager state:
            |  Active Records by Provider:
            |    gps:
            |      UpdateRecord[gps test.app(10201 foreground) Request[ACCURACY_FINE gps requested=+1s0ms fastest=+1s0ms] null]
            |      UpdateRecord[gps com.google.android.gms(10122 background) Request[ACCURACY_FINE gps requested=+5s0ms fastest=0] WorkSource{10201 test.app}]
            |    passive:
            |      UpdateRecord[passive test.app(10201 background) Request[POWER_NONE passive fastest=0] null]
            |  Active GnssMeasurement Listeners:
            |    1 10201 test.app
        """.trimMargin()
        val old = AppUsageDumps.locations(api29, "test.app", uid)
        assertEquals(listOf("gps", "gps", "passive"), old.map { it.provider })
        assertEquals(listOf(1_000L, 5_000L, 0L), old.map { it.intervalMs })
        assertEquals(listOf(false, true, false), old.map { it.onBehalf })
        assertTrue(old.none { it.hasActive() })
        assertFalse(old.last().hasIntervalMs())
        val api30 = """
            |Location Manager State:
            |  Active Records by Provider:
            |    network:
            |      UpdateRecord[network 812/test.app[tag] (background) Request[POWER_LOW network interval=+1m0s0ms fastestInterval=+10s0ms] WorkSource{10201 test.app}]
            |      UpdateRecord[network 813/test.app.other Request[POWER_LOW network interval=+1m0s0ms fastestInterval=+10s0ms] null]
            |  Historical Records by Provider:
        """.trimMargin()
        val request = AppUsageDumps.locations(api30, "test.app", uid).single()
        assertEquals(60_000, request.intervalMs)
        assertEquals("test.app", request.requesterPackage)
    }

    @Test fun `sensor listeners come from active connections only`() {
        // Captured, with the second connection given to the app.
        val dump = """
            |2 active connections
            |Connection Number: 0${' '}
            |	Operating Mode: NORMAL
            |	 com.android.server.wm.WindowOrientationListener | WakeLockRefCount 0 | uid 1000 | cache size 0 | max cache size 0
            |	 Goldfish 3-axis Accelerometer 0x00000000 | status: active | pending flush events 0${' '}
            |Connection Number: 1${' '}
            |	Operating Mode: NORMAL
            |	 test.app.Motion | WakeLockRefCount 0 | uid 10201 | cache size 0 | max cache size 984
            |	 Goldfish 3-axis Accelerometer 0x00000000 | status: active | pending flush events 0${' '}
            |	 Goldfish 3-axis Gyroscope 0x0000000b | status: First flush pending | pending flush events 1${' '}
            |0 direct connections
            |Previous Registrations:
            |00:35:23 + 0x00000000 pid= 7316 uid=10201 package=test.app.Gone samplingPeriod=200000us batchingPeriod=0us
        """.trimMargin()
        val listeners = AppUsageDumps.sensors(dump, uid)
        assertEquals(listOf("Goldfish 3-axis Accelerometer", "Goldfish 3-axis Gyroscope"), listeners.map { it.sensor })
        assertEquals(setOf("test.app.Motion"), listeners.map { it.listener }.toSet())
        assertEquals(emptyList(), AppUsageDumps.sensors("0 active connections\n0 direct connections\n", uid))
        assertFailsWith<AndroidSystemException> { AppUsageDumps.sensors(dump.replace("2 active", "3 active"), uid) }
        assertFailsWith<AndroidSystemException> { AppUsageDumps.sensors("", uid) }
    }

    @Test fun `app operations merge the uid mode with the package history`() {
        // Captured, except the running camera line, which is synthetic from AppOpsService.
        val operations = AppUsageDumps.operations(
            """
            Uid mode: FINE_LOCATION: ignore
            RECORD_AUDIO: foreground
            READ_CONTACTS: allow; time=+103d13h50m43s775ms ago
            RECORD_AUDIO: allow; time=+32d2h51m44s116ms ago; duration=+5s30ms
            CAMERA: allow; time=+1s0ms ago; rejectTime=+2m0s0ms ago (running)
            """.trimIndent(),
            34,
        ).associateBy { it.name }
        assertEquals(setOf("FINE_LOCATION", "RECORD_AUDIO", "READ_CONTACTS", "CAMERA"), operations.keys)
        val audio = operations.getValue("RECORD_AUDIO")
        assertEquals("foreground", audio.mode)
        assertEquals(5_030, audio.lastDurationMs)
        assertFalse(audio.running)
        val camera = operations.getValue("CAMERA")
        assertTrue(camera.running)
        assertEquals(1_000, camera.lastAccessAgoMs)
        assertEquals(120_000, camera.lastRejectAgoMs)
        assertFalse(operations.getValue("FINE_LOCATION").hasLastAccessAgoMs())
        assertEquals(emptyList(), AppUsageDumps.operations("No operations.\n", 34))
        listOf("", "surprise").forEach { assertFailsWith<AndroidSystemException> { AppUsageDumps.operations(it, 34) } }
    }

    // Captured while the fixture's UsageActivity held everything: API 29 and API 34 emulators.
    @Test fun `a live recording and playback read the same on API 29 and API 34`() {
        val app = "io.github.noamcohen48.tap.fixture"
        val attributes = "content=CONTENT_TYPE_UNKNOWN flags=0x800 tags= bundle=null"
        val format = "1ch 16000Hz ENCODING_PCM_16BIT"
        val session = "source client=MIC, dev=$format -- uid:10146 -- patch:15 -- pack:$app -- format client=$format, dev=$format -- silenced:false -- effects client=, dev="
        val focus = "  source:android.os.BinderProxy@227cab8 -- pack: $app -- client: android.media.AudioManager@ca07712$app.UsageActivity\$\$ExternalSyntheticLambda1@e865ee3 -- gain: GAIN -- flags:  -- loss: none -- notified: true"
        val old = audio(
            focus = "$focus -- uid: 10146 -- attr: AudioAttributes: usage=USAGE_MEDIA $attributes -- sdk:36",
            players = "  ID:39 -- type:android.media.AudioTrack -- u/pid:10146/5447 -- state:started -- attr:AudioAttributes: usage=USAGE_MEDIA $attributes",
            recorders = "riid 47; active? true\n  session:33 -- $session",
        ).replace("Events log:", "Audio event log:")
        val new = audio(
            focus = "$focus -- limbofalse -- uid: 10146 -- attr: AudioAttributes: usage=USAGE_MEDIA $attributes -- sdk:36",
            players = "  AudioPlaybackConfiguration piid:279 deviceId:2 type:android.media.AudioTrack u/pid:10146/5447 state:started attr:AudioAttributes: usage=USAGE_MEDIA $attributes sessionId:297 mutedState:none",
            recorders = "riid 287; active? true\n  session:305 -- $session",
        )
        val expected = AppUsageDumps.audio(new, 10146)
        assertEquals("GAIN", expected.focus.single().gain)
        assertEquals("started", expected.players.single().state)
        assertTrue(expected.recorders.single().active)
        assertEquals(expected, AppUsageDumps.audio(old, 10146))
    }

    @Test fun `the audio server's wake locks name the app by uid alone`() {
        // Captured on API 34; API 29 prints the same.
        val locks = AppUsageDumps.wakeLocks(
            power(
                "PARTIAL_WAKE_LOCK              'tap:usage' ACQ=-3s13ms (uid=10198 pid=8030)",
                "PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-2s852ms (uid=1041 ws=WorkSource{10198})",
                "PARTIAL_WAKE_LOCK              'AudioMix' ACQ=-3s4ms (uid=1041)",
                "PARTIAL_WAKE_LOCK              'AudioIn' ACQ=-2s978ms (uid=1041 ws=WorkSource{10198})",
            ),
            10198,
        )
        assertEquals(listOf("tap:usage" to false, "AudioMix" to true, "AudioIn" to true), locks.map { it.tag to it.onBehalf })
    }

    @Test fun `API 29 does not say whether an app operation runs`() {
        // Captured on API 29 while the app was recording.
        val recording = "RECORD_AUDIO: allow; time=+2s568ms ago; duration=+2s568ms"
        assertFalse(AppUsageDumps.operations(recording, 29).single().hasRunning())
        // Captured on API 34, likewise, and after a recording.
        assertTrue(AppUsageDumps.operations("RECORD_AUDIO: allow; time=+3s117ms ago (running)", 34).single().running)
        val finished = AppUsageDumps.operations("RECORD_AUDIO: allow; time=+32d2h51m44s116ms ago; duration=+5s30ms", 34).single()
        assertTrue(finished.hasRunning() && !finished.running)
    }
}
