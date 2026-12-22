plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.spring)
    alias(libs.plugins.spring.boot)
    alias(libs.plugins.spring.dependency.management)
}

dependencies {
    implementation(project(":proto"))
    implementation("org.springframework.boot:spring-boot-starter-web")
    implementation("org.springframework.boot:spring-boot-starter-grpc-client")
    implementation("org.jetbrains.kotlin:kotlin-reflect")
    // Lets Jackson build Kotlin data classes from JSON (constructor params, null-safety).
    implementation("tools.jackson.module:jackson-module-kotlin")
    // Lets Spring MVC accept a Kotlin Flow as a controller return value (used for SSE).
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-reactor")
    // /actuator/health/liveness and /readiness for the Kubernetes probes.
    implementation("org.springframework.boot:spring-boot-starter-actuator")
    testImplementation("org.springframework.boot:spring-boot-starter-test")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit5")
    testRuntimeOnly("org.junit.platform:junit-platform-launcher")
}

kotlin {
    jvmToolchain(21)
    compilerOptions {
        freeCompilerArgs.addAll("-Xjsr305=strict")
    }
}

tasks.withType<Test> {
    useJUnitPlatform()
}