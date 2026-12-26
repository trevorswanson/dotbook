plugins {
    id("com.android.application") version "9.5.3" apply false
    id("org.jetbrains.kotlin.jvm") version "2.5.0" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.5.0" apply false
    id("io.github.takahirom.roborazzi") version "1.84.0" apply false
}

// ./gradlew ktfmtFormat lays the Kotlin code out, and ktfmtCheck fails if it isn't. The width is in .editorconfig.
val ktfmt = configurations.create("ktfmt")

dependencies { ktfmt("com.facebook:ktfmt:0.64:with-dependencies@jar") }

val kotlinFiles =
    fileTree(rootDir) {
        include("*.kts", "*/*.kts", "*/src/**/*.kt")
        exclude("**/ui/Tokens.kt") // made by design/build.mjs
    }

fun ktfmtTask(name: String, vararg options: String) =
    tasks.register<JavaExec>(name) {
        val files = kotlinFiles
        classpath = ktfmt
        mainClass = "com.facebook.ktfmt.cli.Main"
        args("--kotlinlang-style", "--enable-editorconfig", "--quiet", *options)
        argumentProviders.add { files.map { it.path } }
    }

ktfmtTask("ktfmtFormat")

ktfmtTask("ktfmtCheck", "--dry-run", "--set-exit-if-changed")
