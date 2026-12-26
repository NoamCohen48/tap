package io.github.noamcohen48.tap.host

import java.io.Closeable
import java.nio.file.Path
import java.util.concurrent.CountDownLatch
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir

class TempFilesTest {
    @TempDir lateinit var root: Path

    @Test
    fun `the file is the user's own and gone however the block ends`() =
        runBlocking<Unit> {
            val directory = root.resolve("uploads")
            val used = withTempFile("a", ".apk", directory) { it.also { file -> assertEquals(2, file.getPosixFilePermissions().size) } }
            assertTrue(!used.exists())
            assertFailsWith<IllegalStateException> { withTempFile("a", ".apk", directory) { error("no") } }
            val started = CompletableDeferred<Unit>()
            val job =
                launch {
                    withTempFile("a", ".apk", directory) {
                        started.complete(Unit)
                        awaitCancellation()
                    }
                }
            started.await()
            job.cancelAndJoin()
            assertEquals(emptyList(), directory.listDirectoryEntries())
        }

    @Test
    fun `a file opened as the caller is cancelled is closed`() =
        runBlocking<Unit> {
            val opening = CompletableDeferred<Unit>()
            val open = CountDownLatch(1)
            val closed = AtomicBoolean()
            val job =
                launch(Dispatchers.Default) {
                    withOpened({
                        opening.complete(Unit)
                        open.await()
                        Closeable { closed.set(true) }
                    }) { error("cancelled before it could run") }
                }
            opening.await()
            job.cancel()
            open.countDown()
            job.join()
            assertTrue(closed.get())
        }
}
