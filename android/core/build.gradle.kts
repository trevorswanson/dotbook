plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { compilerOptions { jvmTarget = org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17 } }

java {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
}

dependencies {
    api("org.jetbrains.kotlinx:kotlinx-serialization-json:1.13.0")
    implementation("org.bouncycastle:bcprov-jdk18on:1.87")
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    // The tests start the real server. Build it first: (cd server && go build -o ../build/dotbook .)
    inputs
        .files(rootProject.file("../build/dotbook"), rootProject.file("../spec"))
        .withPropertyName("serverAndSpec")
        .optional()
    systemProperty("repo", rootProject.file("..").path)
}
