# tellev Dependency Report
Generated: 2026-08-25

Chat HTML uses @fortawesome/fontawesome-free 6.5.2 (npm). The local stylesheet
combines fontawesome, solid, regular and brands with relative WOFF2 URLs only.
See [Font Awesome Free licenses](app/src/main/assets/fontawesome/LICENSE.txt).

- androidx.activity:activity-compose:1.10.1
- androidx.compose.material3:material3:1.3.1
- androidx.compose.material:material-icons-extended:1.7.6
- androidx.compose.ui:ui-tooling-preview:1.7.6
- androidx.compose.ui:ui-tooling:1.7.6
- androidx.compose.ui:ui:1.7.6
- androidx.compose:compose-bom:2024.12.01
- androidx.core:core-ktx:1.16.0
- androidx.lifecycle:lifecycle-runtime-ktx:2.8.7
- androidx.lifecycle:lifecycle-viewmodel-compose:2.8.7
- androidx.navigation:navigation-compose:2.8.7
- androidx.window:window:1.3.0
- com.airbnb.android:lottie-compose:6.6.0 (includes com.airbnb.android:lottie:6.6.0)
- com.squareup.okhttp3:okhttp:4.12.0
- io.coil-kt:coil-compose:2.7.0
- wang.harlon.quickjs:wrapper-android:3.2.3 (MIT; QuickJS MIT — 16KB 页对齐独立轻量 QuickJS 逻辑运行环境，避免无界面插件占用 WebView)
- junit:junit:4.13.2
- org.commonmark:commonmark-ext-gfm-tables:0.23.0
- org.commonmark:commonmark:0.23.0
- org.jetbrains.kotlin:kotlin-stdlib:2.1.21
- org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.1
- org.jetbrains.kotlinx:kotlinx-coroutines-core:1.10.1
- org.jetbrains.kotlinx:kotlinx-serialization-json:1.8.1
- org.yaml:snakeyaml:2.3
- tellev:app:unspecified

## WeChat call effects

[Lottie Compose 6.6.0](https://github.com/airbnb/lottie-android/tree/v6.6.0)
plays the three bundled [call animations](app/src/main/assets/guide/wechat/call/README.md)
offline. The Android player and Compose adapter use Apache-2.0. Their two AARs
total 557,633 bytes before dexing and packaging. The three animation JSON files
total 769,253 bytes before compression. Only the effect currently playing needs
a composition. The simpler poke and heart effects use native Compose drawing.
Hand-drawing the remaining three effects would remove the Lottie dependency
and require recreating their vector paths and timing.
