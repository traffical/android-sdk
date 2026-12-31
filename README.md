# Traffical Android SDK

Kotlin SDK for [Traffical](https://traffical.io): experiments, feature flags, and adaptive
optimization in native Android apps.

The SDK downloads a config and resolves every parameter on the device. Reads return immediately, on
any thread. They work offline, and they return your default if anything goes wrong.

> Status: pre-1.0. The API can still change between `0.x` releases. [CHANGELOG.md](CHANGELOG.md)
> lists what changed.

## Install

<!-- x-release-please-start-version -->
```kotlin
dependencies {
    implementation("io.traffical:traffical-android:0.1.0")
}
```
<!-- x-release-please-end -->

It needs Android 5.0 (API 21) and Kotlin 2.1, or Java 8. It adds two libraries to your app: the
Kotlin standard library and `kotlinx-coroutines-core`. R8 needs no extra rules.

## Quick start

Create one client for the whole app and keep it for as long as the process lives.

```kotlin
class MyApplication : Application() {
    val traffical by lazy {
        TrafficalClient(
            this,
            TrafficalClientOptions(
                orgId = "org_acme",
                projectId = "proj_shop",
                env = "production",
                apiKey = "traffical_pk_…",
            ),
        )
    }

    override fun onCreate() {
        super.onCreate()
        traffical.initializeAsync()
    }
}
```

Then read parameters, and track what users do:

```kotlin
val label = traffical.getString("checkout.button.label", default = "Buy now")
val columns = traffical.getInt("search.columns", default = 2)

button.text = label
button.setOnClickListener { traffical.track("checkout_clicked") }
```

The first run has no config until the first download is done, so reads return your defaults. Every
later run starts with the config of the run before. To wait for a config, for example behind a
splash screen:

```kotlin
traffical.waitForReady(timeoutMs = 2_000)
```

To have a config on the first run as well, ship one with the app and pass it as `localConfig`.

`identify` sets the user, `reset` goes back to the anonymous ID of the installation, and
`setContext` sets facts for targeting:

```kotlin
traffical.identify("user_789")
traffical.setContext(mapOf("plan" to "pro"))
```

## Java

Everything works from Java. Suspending functions have a variant with a callback, which runs on the
main thread unless you pass an executor.

```java
TrafficalClientOptions options =
    new TrafficalClientOptions.Builder("org_acme", "proj_shop", "production", "traffical_pk_…").build();
TrafficalClient traffical = new TrafficalClient(context, options);
traffical.waitForReadyAsync(2_000, hasConfig -> show(traffical.getString("checkout.button.label", "Buy now")));
```

## When something goes wrong

The SDK does not throw into your app and does not end it. It rejects a config that is damaged as a
whole and keeps the last good one. A value of the wrong type, or a number that does not fit, gives
you your default.

You can find out what happened:

```kotlin
val details = traffical.getStringDetails("checkout.button.label", default = "Buy now")
details.reason // RESOLVED, DEFAULT, NO_BUNDLE or ERROR
details.error // NOT_FOUND, TYPE_MISMATCH, GENERAL or null
details.layer?.allocationName

traffical.getDiagnostics() // droppedEvents, rejectedBundles, lastError, …
```

Set `onError` in the options to receive every error, for example to send it to your crash reporter.

## Documentation

- [Guide and options](https://docs.traffical.io/sdks/android)
- [sample](sample), a small app
- [SDK specification](https://github.com/traffical/sdk-spec), which this SDK shares with the ones for
  JavaScript, Python, PHP, and Swift. The tests run its vectors, so a user gets the same allocation
  on every platform.

`traffical-core` is the resolution engine without Android. It is a separate artifact because
`traffical-android` is built on it. Its API is not stable yet.

## Contributing

See [CONTRIBUTING.md](CONTRIBUTING.md).

## License

MIT, see [LICENSE](LICENSE).
