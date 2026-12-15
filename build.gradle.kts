
plugins {
    alias(libs.plugins.kotlin.jvm) apply false
    alias(libs.plugins.kotlin.spring) apply false
    alias(libs.plugins.kotlin.jpa) apply false
    alias(libs.plugins.spring.boot) apply false
    alias(libs.plugins.spring.dependency.management) apply false
    alias(libs.plugins.protobuf) apply false
}

allprojects {
    group = "com.example.auctionsystem"
    version = "0.0.1"
}


subprojects {
    // Servers run in UTC. Also: Windows reports India as "Asia/Calcutta", an old alias that
    // the Postgres 18 image no longer knows, and the JDBC driver sends it when connecting.
    tasks.withType<Test>().configureEach { systemProperty("user.timezone", "UTC") }
    tasks.withType<JavaExec>().configureEach { systemProperty("user.timezone", "UTC") }
}