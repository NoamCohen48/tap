package io.github.noamcohen48.tap.host

import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.getPosixFilePermissions
import kotlin.io.path.listDirectoryEntries
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.CompletableDeferred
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
}
