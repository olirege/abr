package dev.abr

import dev.abr.parsers.JunitXmlParser
import dev.abr.parsers.LintParser
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class JunitAndLintParserTest {
    @Test
    fun parsesFailedTestAndInProjectFrame() {
        val project = createTempProject()
        val testSrc = File(project, "app/src/test/java/com/example/MathTest.kt")
        testSrc.parentFile.mkdirs()
        testSrc.writeText("class MathTest")
        val xml = File(project, "app/build/test-results/testDebugUnitTest/TEST-com.example.MathTest.xml")
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <testsuite name="com.example.MathTest" tests="1" failures="1">
              <testcase name="addsWrong" classname="com.example.MathTest" time="0.01">
                <failure message="expected:&lt;4&gt; but was:&lt;5&gt;" type="org.junit.ComparisonFailure">
            org.junit.ComparisonFailure: expected:&lt;4&gt; but was:&lt;5&gt;
            	at org.junit.Assert.assertEquals(Assert.java:117)
            	at com.example.MathTest.addsWrong(MathTest.kt:12)
                </failure>
              </testcase>
            </testsuite>
            """.trimIndent(),
        )
        val failure = JunitXmlParser.parseProject(ParseOptions(project)).single()
        assertEquals("test", failure.kind)
        assertEquals("com.example.MathTest", failure.className)
        assertEquals("addsWrong", failure.method)
        assertEquals("app/src/test/java/com/example/MathTest.kt", failure.file)
        assertEquals(12, failure.line)
        assertTrue(failure.message.contains("expected"))
        assertEquals(":app:testDebugUnitTest", failure.task)
    }

    @Test
    fun parsesLintXmlErrorsOnlyByDefault() {
        val project = createTempProject()
        val xml = File(project, "app/build/reports/lint-results-debug.xml")
        xml.parentFile.mkdirs()
        xml.writeText(
            """
            <?xml version="1.0" encoding="UTF-8"?>
            <issues format="6">
              <issue id="NewApi" severity="Error" message="Call requires API level 26" >
                <location file="${project.absolutePath}/app/src/main/java/com/example/MainActivity.kt" line="14" column="9"/>
              </issue>
              <issue id="HardcodedText" severity="Warning" message="Hardcoded string">
                <location file="${project.absolutePath}/app/src/main/res/layout/activity_main.xml" line="3" column="5"/>
              </issue>
            </issues>
            """.trimIndent(),
        )
        val errors = LintParser.parseProject(ParseOptions(project), log = "")
        assertEquals(1, errors.size)
        assertEquals("NewApi", errors.single().ruleId)
        assertEquals(14, errors.single().line)
        assertEquals("app/src/main/java/com/example/MainActivity.kt", errors.single().file)

        val all = LintParser.parseProject(ParseOptions(project, includeWarnings = true), log = "")
        assertEquals(2, all.size)
    }

    @Test
    fun parsesLintSarifAndResolvesRuleLevel() {
        val project = createTempProject()
        val sarif = File(project, "app/build/reports/lint-results-debug.sarif")
        sarif.parentFile.mkdirs()
        sarif.writeText(
            """
            {
              "version": "2.1.0",
              "runs": [{
                "tool": { "driver": { "name": "Android Lint", "rules": [
                  { "id": "NewApi", "defaultConfiguration": { "level": "error" } }
                ]}},
                "results": [{
                  "ruleId": "NewApi",
                  "message": { "text": "Call requires API level 26" },
                  "locations": [{
                    "physicalLocation": {
                      "artifactLocation": { "uri": "app/src/main/java/com/example/MainActivity.kt" },
                      "region": { "startLine": 14, "startColumn": 9 }
                    }
                  }]
                }]
              }]
            }
            """.trimIndent(),
        )
        val failure = LintParser.parseSarif(sarif, ParseOptions(project)).single()
        assertEquals("error", failure.severity)
        assertEquals(14, failure.line)
        assertEquals(9, failure.column)
    }

    private fun createTempProject(): File {
        val dir = File.createTempFile("abr", "proj").apply {
            delete()
            mkdirs()
        }
        dir.deleteOnExit()
        return dir
    }
}
