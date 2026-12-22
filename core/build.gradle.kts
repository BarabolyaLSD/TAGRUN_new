// Чиста Kotlin/JVM-логіка гри (протокол, видимість, передача мітки). Жодного android.* — тому тести йдуть без емулятора.
plugins { id("org.jetbrains.kotlin.jvm") }

kotlin { jvmToolchain(17) }

dependencies {
    testImplementation("junit:junit:4.13.2")
}

tasks.test {
    useJUnit()
    jvmArgs("-Dfile.encoding=UTF-8")
    testLogging { events("failed"); exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL }
}
