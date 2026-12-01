import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
}

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

dependencies {
    api(libs.kotlinx.serialization.json)
    api(libs.kotlinx.coroutines.core)
    // MQTT over WebSocket for the built-in online lobby (the HttpClient engine is chosen by the caller).
    implementation(libs.ktor.client.websockets)
    testImplementation(libs.kotlin.test)
    // Integration test of the MQTT client against a real broker over WebSockets (see MqttBrokerIT).
    testImplementation(libs.ktor.client.okhttp)
    testImplementation(libs.ktor.client.websockets)
}
