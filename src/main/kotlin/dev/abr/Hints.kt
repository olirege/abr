package dev.abr

object Hints {
    fun forCompile(message: String): String {
        val m = message.lowercase()
        return when {
            "unresolved reference" in m ->
                "The compiler cannot find this name. Check spelling, imports, and the module classpath."
            "initializer type mismatch" in m || "type mismatch" in m ->
                "The value's type does not match the type required at this location."
            "cannot find symbol" in m ->
                "javac cannot resolve this class, method, or variable. Check imports and dependencies."
            "incompatible types" in m ->
                "The assigned or passed value has a type javac cannot convert to the required type."
            "does not exist" in m && ("package " in m || "cannot find symbol" in m) ->
                "The compiler cannot resolve this package or type. Add the missing import or dependency."
            "package " in m && "does not exist" in m ->
                "The compiler cannot resolve this package or type. Add the missing import or dependency."
            "constructor " in m && "cannot be applied" in m ->
                "The constructor call does not match any declared parameter list. Check the argument count and types."
            "expecting" in m || "syntax error" in m ->
                "The source is not valid Kotlin or Java at this location."
            else ->
                "Fix the compile error at this file and line, then rerun the same Gradle tasks."
        }
    }

    fun forTest(message: String): String {
        val m = message.lowercase()
        return when {
            ("expected" in m && "but was" in m) || ("expected" in m && "actual" in m) ->
                "The assertion compared two values that did not match. Inspect the expected and actual values at this line."
            "assertion" in m ->
                "The test assertion failed. Read the assertion message and the in-project stack frame."
            else ->
                "The test threw or failed at the reported in-project frame. Start from that file and line."
        }
    }

    fun forLint(ruleId: String?, message: String): String {
        val id = ruleId.orEmpty()
        return when (id) {
            "NewApi" ->
                "This API is newer than minSdk. Raise minSdk, guard the call with a version check, or use a compatible API."
            "MissingPermission" ->
                "The code uses a permission that is not declared in the manifest."
            "HardcodedDebugMode" ->
                "Remove android:debuggable from the manifest; the build type should control it."
            else ->
                if (message.isNotBlank()) {
                    "Android lint reported ${id.ifBlank { "an error" }}. Fix the issue at this location or suppress it with a documented reason."
                } else {
                    "Android lint reported an error at this location."
                }
        }
    }

    fun forManifest(message: String): String {
        val m = message.lowercase()
        return when {
            "minsdkversion" in m && "cannot be smaller" in m ->
                "The app minSdk is lower than a library minSdk. Raise the app minSdk or lower the library minSdk."
            "tools:replace" in m || "suggestion: add" in m ->
                "Two manifests declare the same attribute with different values. Align them or add a tools:replace merger rule."
            else ->
                "The manifest merger rejected this declaration. Compare the app manifest with library manifests."
        }
    }

    fun forAapt(message: String, nearby: String? = null): String {
        val base = "AAPT could not compile or link this resource. Check the resource name, file, and referenced value."
        return if (nearby.isNullOrBlank()) base else "$base Nearby resource name: $nearby."
    }

    fun forDependency(message: String): String =
        "Gradle could not resolve a dependency. Check the coordinate, version, and repositories."

    fun forConfiguration(message: String): String =
        "Gradle failed while configuring the build. Open the cited build file and line."

    fun forGradle(message: String): String =
        "Gradle failed this task. Use the message and excerpt; the full log is next to the report if you need more context."

    fun forGradleProblem(message: String): String =
        "Gradle reported this problem in the problems report. Use the file, line, and suggested solution when present."

    fun forHilt(message: String): String {
        val missing = Regex("""([\w.$]+)\s+cannot be provided""").find(message)?.groupValues?.get(1)
        val target = missing ?: "the missing type"
        return "Hilt/Dagger cannot provide $target. Add an @Inject constructor, @Provides method, or @Binds declaration, then rebuild."
    }

    fun forKsp(message: String): String =
        "KSP rejected this symbol. Fix the annotated declaration or the processor configuration, then rerun the ksp task."

    fun forKapt(message: String): String =
        "KAPT annotation processing failed. Fix the annotated source or processor options, then rerun the kapt task."

    fun forMissingClass(className: String?): String {
        val target = className ?: "the missing class"
        return "Add the dependency that provides $target. If the reference is optional, add a narrow -dontwarn rule or a keep rule for the referencing class."
    }

    fun forDuplicateClass(className: String): String =
        "Two artifacts contain $className. Exclude or remove one of the duplicate dependencies, then rebuild."

    fun forR8(message: String): String =
        "R8 could not finish. Read the missing-class or keep-rule errors and update the shrinker rules."
}
