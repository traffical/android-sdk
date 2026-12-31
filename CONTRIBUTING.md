# Contributing to the Traffical Android SDK

## Set up

You need JDK 21 and the Android SDK. Android Studio brings both. Gradle downloads everything else.

```bash
git clone --recurse-submodules https://github.com/traffical/android-sdk
cd android-sdk
./gradlew check
```

If `sdk-spec` is empty, run `git submodule update --init`. The tests read their vectors from it.

## Modules

| Module | What it is |
|--------|------------|
| `traffical-core` | The engine: config parser, JSON, hashing, conditions, event format. Plain Kotlin, no Android. Published. |
| `traffical-android` | The client: storage, network, event queue, identity, lifecycle. Published. |
| `spec-testkit` | Reads the vectors of sdk-spec and the recorded parity cases. Used by all tests. |
| `device-tests` | An app that runs the vectors and the whole client on a device, minified by R8. |
| `sample` | A small app that uses the SDK. |
| `parity` | Scripts that compare this engine with the JavaScript and Python ones. |

## Rules for the code

- Nothing may escape into the app. A public function contains its errors with `errors.contain` and
  returns the default.
- No disk and no network on the thread of the caller. The device tests fail if the main thread does
  either.
- No new runtime dependencies, no reflection, no keep rules.
- API 21 has no Java 8 library. `./gradlew check` fails if you call something that it lacks.
- The spec decides how parameters are resolved. If another SDK behaves differently, sort it out in
  [sdk-spec](https://github.com/traffical/sdk-spec) first.

`./gradlew ktlintFormat` formats the code. `./gradlew check` runs all tests, lint, the format check
and the API check. If you changed the public API on purpose, run `./gradlew apiDump` and commit the
`.api` files.

## More tests

These also run in CI. Run them if you touch the engine, the event queue or the build.

```bash
# On the connected device or emulator, with R8. --production also connects to the real server.
scripts/device-tests.sh

# Random damage to configs. The seed makes a failure repeatable.
./gradlew :traffical-core:test --tests '*BundleParserTest' -Ptraffical.fuzzIterations=1000000 -Ptraffical.fuzzSeed=7

# Random configs and patterns, answered by the JavaScript SDK and then by this one.
cd parity && npm ci && mkdir -p build
node generate.mjs --cases 20000 --seed 7 > build/cases.jsonl
node patterns.mjs --cases 200000 --seed 7 > build/patterns.jsonl
cd ..
./gradlew :traffical-core:test --tests '*ParityTest' --tests '*PatternsTest' \
    -Ptraffical.parityCases="$PWD/parity/build/cases.jsonl" \
    -Ptraffical.patternCases="$PWD/parity/build/patterns.jsonl"
```

`./gradlew check` runs a small recorded part of the parity cases. If the spec changes how something
is resolved, record them again with the commands at the top of `parity/generate.mjs` and
`parity/patterns.mjs`.

## The sample app

Put the values of a project into `~/.gradle/gradle.properties`. Without them, the app uses the config
in its assets and stays offline.

```properties
traffical.sample.orgId=org_…
traffical.sample.projectId=proj_…
traffical.sample.env=production
traffical.sample.apiKey=traffical_pk_…
```

## Update the spec

`sdk-spec` is pinned to a release. CI fails once there is a newer one.

```bash
git -C sdk-spec fetch --tags && git -C sdk-spec checkout <tag>
git add sdk-spec
```

New vectors run without a change to the tests.

## Release

Use [conventional commits](https://www.conventionalcommits.org). `feat:` and `fix:` end up in the
changelog. The release workflow keeps a pull request open that raises the version and writes
`CHANGELOG.md`. Merge it to tag the version and publish it to Maven Central. If only publishing
fails, start the workflow by hand with the tag.
