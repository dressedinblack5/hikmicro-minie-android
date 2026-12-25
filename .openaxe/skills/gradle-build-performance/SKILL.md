---
name: gradle-build-performance
description: >-
  Optimize this project's Gradle build (Groovy DSL, Java-only Android app,
  Gradle 8.9, AGP 8.7.3): profiling, configuration cache, build cache and the
  JDK 21 daemon pin.
---
# Gradle Build Performance (this project)

Context: single-module Android app in Java, Groovy DSL, Gradle 8.9, AGP 8.7.3, compileSdk/targetSdk 35. The daemon JVM is pinned to JDK 21 by `gradle/gradle-daemon-jvm.properties` (foojay resolver in `settings.gradle`), so run `unset JAVA_HOME; ./gradlew ...` - a newer JDK in PATH breaks Gradle 8.9.

## Workflow
1. Measure the baseline: clean and incremental build times.
2. Profile: `./gradlew assembleDebug --profile` (report in `build/reports/profile/`).
3. Identify the phase: configuration vs execution vs dependency resolution.
4. Apply ONE optimization.
5. Re-measure and compare.

## Diagnostics
```bash
unset JAVA_HOME
./gradlew assembleDebug --profile
./gradlew :app:compileDebugJavaWithJavac --info
./gradlew --version          # confirm the JVM in use
```

## Phases
| Phase | What runs | Typical issue |
|---|---|---|
| Initialization | `settings.gradle` | too many includes (n/a: one module) |
| Configuration | every `build.gradle` | eager task creation, plugin overhead |
| Execution | tasks | cache misses, non-incremental tasks |

## Optimizations that apply here (Groovy DSL)
1. Configuration cache: `org.gradle.configuration-cache=true` (AGP 8.7 supports it; verify the whole build still passes).
2. Build cache: `org.gradle.caching=true`.
3. Parallel: `org.gradle.parallel=true` (marginal with one module).
4. Heap: the current `-Xmx2g` is fine for one module.
5. Non-transitive R classes: already on.
6. Pin dependencies: no `+` or dynamic versions in `app/build.gradle`.
7. Repository order: `google()` before `mavenCentral()` in `settings.gradle` - already the case.
8. No configuration-time I/O: no file reads or network calls inside build scripts.
9. Lazy task configuration: `tasks.register(...)`, never `tasks.create(...)`.
10. Keep `gradle.properties` stable - editing it invalidates the configuration cache.

Not applicable here: kapt/KSP (Java only), `includeBuild` monorepo tricks, Kotlin daemon settings.

## JDK pin (the common trap)
- `unset JAVA_HOME` before every `./gradlew`.
- The daemon JDK comes from `gradle/gradle-daemon-jvm.properties` via the foojay resolver; do not change JDK settings casually.
- `./gradlew --version` shows the active JVM.

## Verification checklist
- [ ] `./gradlew test assembleDebug lintDebug` green after each change.
- [ ] Second run reuses the configuration cache ("Reusing configuration cache").
- [ ] No dynamic dependency versions.
- [ ] No new warnings in the build output.
