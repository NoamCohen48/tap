package io.github.noamcohen48.tap.host

import io.github.noamcohen48.tap.api.v1.HeapClassesQuery
import io.github.noamcohen48.tap.api.v1.TraceAnalysisHeader
import io.github.noamcohen48.tap.host.ObfuscationMappings.original
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.io.TempDir
import java.nio.file.Files
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class ObfuscationMappingsTest {
    @TempDir lateinit var dir: Path

    /** As R8 8.x writes it: a header, JSON comments, members with line ranges. */
    private val r8 =
        """
        # compiler: R8
        # compiler_version: 8.7.18
        # {"id":"com.android.tools.r8.mapping","version":"2.2"}
        com.shop.CheckoutActivity -> a.b:
        # {"id":"sourceFile","fileName":"CheckoutActivity.kt"}
            com.shop.Cart cart -> c
            1:4:void onCreate(android.os.Bundle):21:24 -> onCreate
              # {"id":"com.android.tools.r8.synthesized"}
        com.shop.Cart${'$'}Item -> a.c:
        """.trimIndent()

    private fun mapping(text: String): Path = Files.writeString(dir.resolve("mapping.txt"), text)

    @Test
    fun `an R8 mapping restores class and field names`() {
        val names = ObfuscationMappings.read(mapping(r8))
        assertEquals("com.shop.CheckoutActivity", names.original("a.b"))
        assertEquals("com.shop.Cart\$Item[][]", names.original("a.c[][]"))
        assertEquals("java.lang.Class<com.shop.CheckoutActivity>", names.original("java.lang.Class<a.b>"))
        assertEquals("java.lang.String", names.original("java.lang.String"))
        assertEquals("cart", names.deobfuscateFieldName("a.b", "c"))
    }

    @Test
    fun `a file that is not a mapping is the caller's error`() {
        assertFailsWith<AnalysisInputException> { ObfuscationMappings.read(mapping("hello\nworld\n")) }
        assertFailsWith<AnalysisInputException> { ObfuscationMappings.read(mapping("")) }
    }

    @Test
    fun `heap classes carry the mapping's names`() =
        runBlocking<Unit> {
            val rows = QueryRows(listOf("name", "heap_type", "instances", "shallow", "native"), listOf(listOf("a.b", "app", 1L, 72L, 0L)))
            val shell =
                object : TraceQueries {
                    override fun query(sql: String) = rows

                    override fun close() {}
                }
            val header = TraceAnalysisHeader.newBuilder().setHeapClasses(HeapClassesQuery.getDefaultInstance()).build()
            val trace = Files.write(dir.resolve("t.hprof"), byteArrayOf(1))
            val response = TraceAnalyzer("tp", open = { _, _, _ -> shell }, versionOf = { "v" }).analyze(trace, header, 10_000, mapping(r8))
            assertEquals("com.shop.CheckoutActivity", response.heapClassesList.single().className)
        }
}
