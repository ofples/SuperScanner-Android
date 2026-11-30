# Third-party notices

SuperScanner's original source is available under the [MIT License](LICENSE). It uses third-party libraries and build tools that remain under their own licenses. Gradle resolves these dependencies from their respective repositories during a build; the source snapshot does not redistribute their binaries.

## Direct Android app dependencies

- AndroidX Activity, Browser, Compose, Lifecycle, and AndroidX Test: Apache License 2.0. See the [AndroidX license](https://developer.android.com/license).
- Kotlin and kotlinx.coroutines: Apache License 2.0. See [Kotlin's license](https://github.com/JetBrains/kotlin/blob/master/license/LICENSE.txt).
- OkHttp and Okio: Apache License 2.0. See [OkHttp's license](https://github.com/square/okhttp/blob/master/LICENSE.txt) and the [Okio project](https://github.com/square/okio).
- ZXing core: Apache License 2.0. See the [ZXing project](https://github.com/zxing/zxing).
- JUnit 4: Eclipse Public License 1.0. See the [JUnit license](https://github.com/junit-team/junit4/blob/main/LICENSE).
- MockWebServer: Apache License 2.0; distributed with OkHttp. See [OkHttp](https://github.com/square/okhttp).

Android Gradle Plugin, Kotlin Gradle plugins, Gradle, and transitive dependencies are also used as development/build tools. Their applicable license texts and notices are published by their upstream projects. Consult the resolved dependency metadata for the exact versions in a particular build.
