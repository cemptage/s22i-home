// Strava integration: OAuth, FIT upload and an offline-safe upload queue.
// Pure Kotlin/JVM (no Android dependencies) so it can be unit-tested on any machine;
// the Android wiring lives in :app (org.s22ihome.app.strava).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    api(project(":core"))

    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
    testImplementation(libs.coroutines.test)
}
