# Contributing

Contributions are welcome. Please open an issue first for larger changes.

## Prerequisites

- JDK 17 or later to start the Gradle wrapper. Gradle runs on JDK 25 (`gradle/gradle-daemon-jvm.properties`; the linters run on it) and compiles with JDK 17 for Java 17 bytecode, so the plugin still runs on a Java 17 worker. Gradle uses installed JDKs or downloads the missing ones through the foojay toolchain resolver.
- Docker with Compose v2, for the end-to-end test.

## Workflow

```bash
./gradlew spotlessApply   # format the code before committing
./gradlew check           # unit tests, Spotless, Checkstyle, SpotBugs
./gradlew e2eTest         # end-to-end test on all supported Kafka versions (needs Docker)
```

See [e2e/README.md](./e2e/README.md) for details of the end-to-end test.

Keep each pull request to one logical change, and use [Conventional Commits](https://www.conventionalcommits.org/) style messages (`feat:`, `fix:`, `docs:`, ...). Update `CHANGELOG.md` for user-visible changes.

## Ignoring the formatting commit in git blame

The repository was reformatted in one commit. To hide it in `git blame`, run once:

```bash
git config blame.ignoreRevsFile .git-blame-ignore-revs
```
