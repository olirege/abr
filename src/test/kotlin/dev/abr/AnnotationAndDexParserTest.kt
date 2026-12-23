package dev.abr

import dev.abr.parsers.AnnotationProcessorParser
import dev.abr.parsers.CompileParser
import dev.abr.parsers.DexShrinkerParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AnnotationAndDexParserTest {
    private val projectDir = File("/tmp/abr-project")

    @Test
    fun parsesKspLocatedError() {
        val log = """
            > Task :app:kspDebugKotlin FAILED
            e: [ksp] /tmp/abr-project/app/src/main/java/com/example/abr/Broken.kt:12: abr fixture: deliberate KSP failure
        """.trimIndent()
        val failure = AnnotationProcessorParser.parse(log, ParseOptions(projectDir)).single()
        assertEquals("ksp", failure.kind)
        assertEquals(":app:kspDebugKotlin", failure.task)
        assertEquals("app/src/main/java/com/example/abr/Broken.kt", failure.file)
        assertEquals(12, failure.line)
        assertTrue(failure.message.contains("deliberate KSP failure"))
        assertTrue(CompileParser.parse(log, ParseOptions(projectDir)).isEmpty())
    }

    @Test
    fun parsesKspBareErrorAndWrapper() {
        val log = """
            > Task :app:kspDebugKotlin FAILED
            e: [ksp] The class must not have type parameters.
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:kspDebugKotlin'.
            > A failure occurred while executing com.google.devtools.ksp.gradle.KspAAWorkerAction
        """.trimIndent()
        val failures = AnnotationProcessorParser.parse(log, ParseOptions(projectDir))
        assertEquals("ksp", failures.single().kind)
        assertTrue(failures.single().message.contains("type parameters"))
    }

    @Test
    fun parsesKaptJavacStyleError() {
        val log = """
            > Task :app:kaptDebugKotlin FAILED
            /tmp/abr-project/app/src/main/java/com/example/abr/Broken.java:8: error: abr fixture: deliberate KAPT failure
            error: annotation processing failed
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:kaptDebugKotlin'.
            > Compilation failed; see the compiler error output for details.
        """.trimIndent()
        val failures = AnnotationProcessorParser.parse(log, ParseOptions(projectDir))
        assertTrue(failures.any { it.kind == "kapt" && it.file?.endsWith("Broken.java") == true && it.line == 8 })
        assertTrue(CompileParser.parse(log, ParseOptions(projectDir)).none { it.file?.endsWith("Broken.java") == true })
    }

    @Test
    fun parsesKaptWrapperWhenNoFileLine() {
        val log = """
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:kaptDebugKotlin'.
            > Compilation failed; see the compiler error output for details.
        """.trimIndent()
        val failure = AnnotationProcessorParser.parse(log, ParseOptions(projectDir)).single()
        assertEquals("kapt", failure.kind)
        assertEquals(":app:kaptDebugKotlin", failure.task)
    }

    @Test
    fun parsesMissingClassAsR8() {
        val log = """
            > Task :app:minifyDebugWithR8 FAILED
            ERROR: Missing classes detected while running R8. Please add the missing classes or apply additional keep rules.
            ERROR: R8: Missing class com.missing.Gone (referenced from: com.example.abr.MainActivity void use())
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:minifyDebugWithR8'.
            > Compilation failed to complete
        """.trimIndent()
        val failures = DexShrinkerParser.parse(log, ParseOptions(projectDir))
        val missing = failures.single { it.message.startsWith("Missing class") }
        assertEquals("r8", missing.kind)
        assertEquals("com.missing.Gone", missing.className)
        assertTrue(missing.hint!!.contains("-dontwarn"))
        assertTrue(missing.hint!!.contains("keep rule"))
        assertTrue(failures.none { it.message == "Compilation failed to complete" })
    }

    @Test
    fun parsesDuplicateClassAsDex() {
        val log = """
            > Task :app:checkDebugDuplicateClasses FAILED
            Duplicate class com.example.dup.Shared found in modules liba.jar (project :liba) and libb.jar (project :libb)
        """.trimIndent()
        val failure = DexShrinkerParser.parse(log, ParseOptions(projectDir)).single()
        assertEquals("dex", failure.kind)
        assertEquals("com.example.dup.Shared", failure.className)
        assertTrue(failure.hint!!.contains("duplicate"))
    }

    @Test
    fun parsesD8DefinedMultipleTimes() {
        val log = """
            > Task :app:mergeLibDexDebug FAILED
            ERROR: /tmp/liba/Shared.dex: D8: Type com.example.dup.Shared is defined multiple times: /tmp/liba/Shared.dex, /tmp/libb/Shared.dex
            Type com.example.dup.Shared is defined multiple times: /tmp/liba/Shared.dex, /tmp/libb/Shared.dex
            Caused by: com.android.tools.r8.CompilationFailedException: Compilation failed to complete, origin: /tmp/liba/Shared.dex
            	at com.android.tools.r8.D8.run(R8_8.13.19_deadbeef:11)
        """.trimIndent()
        val failures = DexShrinkerParser.parse(log, ParseOptions(projectDir))
        val failure = failures.single()
        assertEquals("dex", failure.kind)
        assertEquals("com.example.dup.Shared", failure.className)
        assertTrue(failure.message.contains("defined multiple times"))
        assertTrue(failures.none { it.kind == "r8" })
    }

    @Test
    fun parsesR8CompilationFailedSummary() {
        val log = """
            > Task :app:minifyReleaseWithR8 FAILED
            FAILURE: Build failed with an exception.
            * What went wrong:
            Execution failed for task ':app:minifyReleaseWithR8'.
            > Compilation failed to complete
        """.trimIndent()
        val failure = DexShrinkerParser.parse(log, ParseOptions(projectDir)).single()
        assertEquals("r8", failure.kind)
        assertEquals("Compilation failed to complete", failure.message)
    }
}
