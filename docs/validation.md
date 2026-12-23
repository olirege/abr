# Real-world validation

`abr` was run against two public Android apps cloned read-only outside this repository. Nothing was pushed to those upstream projects.

## Pinned revisions

| Project | Repository | Commit | Why this commit |
| --- | --- | --- | --- |
| Now in Android | `https://github.com/android/nowinandroid` | `a49ed253d75e61a2b6ab80a8da677b57437b08eb` | Last commit before `compileSdk` 37. The pinned tree uses compileSdk 36, Gradle 9.7.1, configuration cache, isolated projects, KSP, Hilt, and Compose. |
| Sunflower | `https://github.com/android/sunflower` | `2a357a31551bb53f3fe80382a9ce6d30bcc8b960` | Repository HEAD at validation time. Single app module, compileSdk 34, AGP 8.4.0, Kotlin 2.0.0, Gradle 8.6, KSP, Hilt, and Compose. |

Passing builds used `:app:assembleDemoDebug` for Now in Android and `:app:assembleDebug` for Sunflower. Each injected breakage was reverted with `git checkout` before the next one.

Token counts are `character count / 4`. Log sizes are from the compact schema 1.2 runs.

## Passing builds

| Project | Task | JSON bytes / tokens | Gradle log bytes / tokens | Result |
| --- | --- | --- | --- | --- |
| Sunflower | `:app:assembleDebug` | 632 / 158 | 2455 / 613 | `status=success`, 0 failures. `tasks` omitted. |
| Now in Android | `:app:assembleDemoDebug` | 646 / 161 | 40539 / 10134 | `status=success`, 0 failures. `tasks` omitted. Configuration cache reused. |

A successful report is a few hundred bytes. The full task list is in `build/abr/timings.json`. An earlier Now in Android success report was 12312 bytes because it listed every task.

After the failing Now in Android resource build was reverted, a later `:app:assembleDemoDebug` stayed successful even though older reports were still on disk. The same check passed for Sunflower.

## Injected breakages

| Project | Breakage | Task | Kind / module / file / line | JSON bytes / tokens | Gradle log bytes / tokens |
| --- | --- | --- | --- | --- | --- |
| Now in Android | Kotlin type error in `ForYouViewModel.kt` | `:app:assembleDemoDebug` | `compile` / `:feature:foryou:impl:compileDemoDebugKotlin` / `ForYouViewModel.kt:53` | 1337 / 334 | 40223 / 10055 |
| Now in Android | Failing unit test | `:feature:bookmarks:impl:testDemoDebugUnitTest` | `test` / `:feature:bookmarks:impl:testDemoDebugUnitTest` / `BookmarksViewModelTest.kt:65` | 1680 / 420 | 14928 / 3732 |
| Now in Android | Hilt missing binding on `ForYouViewModel` | `:app:assembleDemoDebug` | `compile` / `:app:hiltJavaCompileDemoDebug` / `ForYouViewModel.kt:52` | 1792 / 448 | 44105 / 11023 |
| Now in Android | Lint `HardcodedDebugMode` | `:app:lintDemoDebug` | `lint` / `:app:lintDemoDebug` / `app/src/main/AndroidManifest.xml:34` | 1229 / 307 | 76364 / 19091 |
| Now in Android | Missing `@string/abr_missing_resource` | `:app:assembleDemoDebug` | `aapt` / `:app:processDemoDebugResources` / `app/src/main/AndroidManifest.xml:31` | 1338 / 334 | 41060 / 10265 |
| Sunflower | Kotlin type error in `Plant.kt` | `:app:assembleDebug` | `compile` / `:app:compileDebugKotlin` / `Plant.kt:31` | 1217 / 304 | 2726 / 681 |
| Sunflower | Failing unit test | `:app:testDebugUnitTest` | `test` / `:app:testDebugUnitTest` / `PlantTest.kt:37` | 1381 / 345 | 2503 / 625 |
| Sunflower | Missing `@string/abr_missing_resource` | `:app:assembleDebug` | `aapt` / `:app:processDebugResources` / `app/src/main/AndroidManifest.xml:24` | 1288 / 322 | 2513 / 628 |
| Sunflower | Lint `HardcodedDebugMode` | `:app:lintDebug` | `lint` / `:app:lintDebug` / `AndroidManifest.xml:27`, plus the pre-existing lint errors | 3065 / 766 | 3682 / 920 |

Every failure case still reported the injected kind, file, and line.

Sunflower `lintDebug` already fails on the pinned commit with `MissingTranslation` and `ImpliedQuantity`. The injected `HardcodedDebugMode` error was reported with those errors. The two `ImpliedQuantity` issues share the same message, so schema 1.2 collapsed them into one entry with `count: 2` and both locations. The report therefore lists 4 failures covering 5 lint issues.

On Now in Android, the compact failure reports are about 1.2 KB to 1.8 KB, while the Gradle logs are tens of kilobytes.

## Bugs found and fixed

The first real-app pass found these misses:

1. Nested Gradle modules were shortened to the last directory. A bookmarks test was reported as `:impl:testDemoDebugUnitTest` instead of `:feature:bookmarks:impl:testDemoDebugUnitTest`.
2. JUnit XML, lint XML, and the Gradle problems report were read whenever those files existed. A later successful assemble, or a different failing task, still reported the previous test, lint, or Hilt problem.
3. AGP's resource-linking line `ERROR: path:line:col-endLine:endCol: AAPT: error: ...` did not match the AAPT parser, so the `aapt` failure had no file or line.
4. Lint console lines such as `AndroidManifest.xml:34: Error: ... [HardcodedDebugMode]` were also classified as AAPT and manifest failures.
5. A Hilt/Dagger missing-binding error pointed at the generated `*_HiltComponents.java` file. The report now follows the `is injected at` trace back to the requesting ViewModel and uses a Hilt-specific hint.

Regression coverage is in `src/test/kotlin/dev/abr/RealWorldParserTest.kt` and the captured logs under `src/test/resources/captured/`.

## Gaps

- Instrumented tests, release/R8 shrinker failures, and on-device runs were not part of this check.
- Now in Android HEAD was not built, because it requires compileSdk 37.
- The public clones are two Google samples.
- Hilt missing-binding failures are reported as `compile`, because the failing task is `hiltJavaCompile`, not the KSP task.
- `abr parse --from-log` trusts the current problems report when the saved log says a problems report is available. It cannot compare that file's timestamp with the original build.
- The default JSON omits successful task timings. Use `build/abr/timings.json` or `--timings` for the full list.
