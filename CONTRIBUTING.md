# Contributing

Thanks for helping with abr.

## Setup

- Linux
- JDK 17 or newer
- Android SDK, with `ANDROID_HOME` set

```bash
./gradlew test
./gradlew dist
```

Fixture integration tests copy each project under `fixtures/` to a temp directory and run a real Gradle build. Keep those fixtures small and free of personal data.

## Changes

1. Open an issue for bugs and larger features when that helps.
2. Keep the default JSON report compact. Schema changes need a version bump and a schema file update.
3. Add or update a fixture when you add a parser or fix a missed diagnostic.
4. Run `./gradlew test` before opening a pull request.

## Pull requests

Describe the failure or behavior you changed, and name the fixture or test that covers it. Do not commit `local.properties`, SDK paths from your machine, or build outputs.
