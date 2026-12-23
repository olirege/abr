package dev.abr

import dev.abr.parsers.CompileParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class CompileParserTest {
    private val projectDir = File("/tmp/abr-project")

    @Test
    fun parsesKotlin2ErrorWithFileUri() {
        val log = """
            > Task :app:compileDebugKotlin FAILED
            e: file:///tmp/abr-project/app/src/main/java/com/example/Broken.kt:5:27 Initializer type mismatch: expected 'Int', actual 'String'.
        """.trimIndent()
        val failures = CompileParser.parse(log, ParseOptions(projectDir))
        assertEquals(1, failures.size)
        val failure = failures.single()
        assertEquals("compile", failure.kind)
        assertEquals(":app:compileDebugKotlin", failure.task)
        assertEquals("app/src/main/java/com/example/Broken.kt", failure.file)
        assertEquals(5, failure.line)
        assertEquals(27, failure.column)
        assertTrue(failure.message.contains("Initializer type mismatch"))
    }

    @Test
    fun parsesLegacyKotlinError() {
        val log = "e: /tmp/abr-project/app/src/main/java/Foo.kt: (10, 5): Unresolved reference: bar"
        val failure = CompileParser.parse(log, ParseOptions(projectDir)).single()
        assertEquals(10, failure.line)
        assertEquals(5, failure.column)
        assertEquals("Unresolved reference: bar", failure.message)
    }

    @Test
    fun parsesJavacErrorAndSkipsWarningsByDefault() {
        val log = """
            > Task :app:compileDebugJavaWithJavac
            /tmp/abr-project/app/src/main/java/com/example/Broken.java:8: error: cannot find symbol
              symbol:   variable missing
              location: class Broken
            /tmp/abr-project/app/src/main/java/com/example/Broken.java:9: warning: [unchecked] unchecked call
        """.trimIndent()
        val failures = CompileParser.parse(log, ParseOptions(projectDir))
        assertEquals(1, failures.size)
        assertEquals("cannot find symbol", failures.single().message)
        assertEquals(8, failures.single().line)
    }
}
