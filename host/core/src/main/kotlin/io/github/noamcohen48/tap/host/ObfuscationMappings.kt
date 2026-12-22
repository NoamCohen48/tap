package io.github.noamcohen48.tap.host

import shark.ProguardMapping
import shark.ProguardMappingReader
import java.nio.file.Files
import java.nio.file.Path

/** The `mapping.txt` R8 and ProGuard write for a minified build, read with Shark's reader. */
internal object ObfuscationMappings {
    fun read(mapping: Path): ProguardMapping {
        val read =
            try {
                Files.newInputStream(mapping).use { ProguardMappingReader(it).readProguardMapping() }
            } catch (e: Exception) {
                throw AnalysisInputException("Not an R8 / ProGuard mapping: ${e.message}", e)
            }
        // The reader skips lines it does not know, so any text file without a class line "reads".
        val hasClass = Files.newBufferedReader(mapping).use { lines -> lines.lineSequence().any(CLASS_LINE::matches) }
        if (!hasClass) throw AnalysisInputException("Not an R8 / ProGuard mapping: it names no class")
        return read
    }

    /**
     * The original name of a class as Trace Processor prints it: arrays keep their `[]` and a
     * class object its `java.lang.Class<...>`.
     */
    fun ProguardMapping.original(className: String): String =
        when {
            className.endsWith("[]") -> original(className.removeSuffix("[]")) + "[]"
            className.startsWith(CLASS_OBJECT) && className.endsWith(">") -> CLASS_OBJECT + original(className.substring(CLASS_OBJECT.length, className.length - 1)) + ">"
            else -> deobfuscateClassName(className)
        }

    private const val CLASS_OBJECT = "java.lang.Class<"
    private val CLASS_LINE = Regex("""^\S+ -> \S+:\s*$""")
}
