// Structured bike workouts: model, Zwift .zwo / .erg / .mrc import, built-in library, and the
// player that turns "% of FTP over time" into watt targets. Pure Kotlin/JVM, no Android deps;
// the controller that drives the bike lives in :app (org.s22ihome.app.workouts).
plugins {
    alias(libs.plugins.kotlin.jvm)
}

dependencies {
    testImplementation(libs.junit)
    testImplementation(libs.kotlin.test)
    testImplementation(libs.truth)
}
