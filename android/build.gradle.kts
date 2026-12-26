buildscript {
    repositories {
        google()
        // Plugin classpath resolution also consults the buildscript repositories.
        if (System.getenv("CI").equals("true", ignoreCase = true)) {
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        }
        mavenCentral()
    }
    dependencies {
        // AGP 9's built-in Kotlin chooses its KGP from the buildscript classpath.
        // Keep the previously validated Kotlin 2.4.21 compiler without applying
        // the deprecated org.jetbrains.kotlin.android plugin to Android modules.
        classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
        constraints {
            classpath("io.netty:netty-codec-http2:4.2.20.Final")
            classpath("io.netty:netty-codec-http:4.2.20.Final")
            classpath("io.netty:netty-handler:4.2.20.Final")
            classpath("io.netty:netty-codec:4.2.20.Final")
            classpath("io.netty:netty-common:4.2.20.Final")
            classpath("io.netty:netty-buffer:4.2.20.Final")
            classpath("io.netty:netty-transport:4.2.20.Final")
            classpath("io.netty:netty-handler-proxy:4.2.20.Final")
            classpath("org.bouncycastle:bcprov-jdk18on:1.86")
            classpath("org.bouncycastle:bcpkix-jdk18on:1.86")
            classpath("org.bouncycastle:bcutil-jdk18on:1.86")
            classpath("com.google.protobuf:protobuf-java:4.36.2")
            classpath("org.jdom:jdom2:2.0.6.1")
            classpath("commons-io:commons-io:2.22.0")
            classpath("org.apache.commons:commons-compress:1.28.0")
            classpath("org.bitbucket.b_c:jose4j:0.9.7")
        }
    }
}

plugins {
    id("com.android.application") version "9.3.3" apply false
    id("com.android.library") version "9.3.3" apply false
    id("org.jetbrains.kotlin.plugin.compose") version "2.4.21" apply false
}

// Patch transitive CVEs in AGP's internal host-tooling configurations (androidLintTool,
// unified-test-platform-*) without altering app runtime dependencies.
// Use binary-compatible Netty 4.1.x (>= 4.1.137.Final) for grpc-netty 1.57/1.69.
subprojects {
    configurations.configureEach {
        if (name == "androidLintTool" || name.startsWith("unified-test-platform-")) {
            resolutionStrategy.eachDependency {
                when (requested.group) {
                    "io.netty" -> if (requested.version.orEmpty().startsWith("4.1.")) {
                        useVersion("4.1.137.Final")
                        because("Fix critical/high Netty 4.1.x CVEs in AGP UTP tooling while keeping 4.1 ABI for grpc-netty")
                    }
                    "org.bouncycastle" -> if (
                        requested.name in setOf("bcprov-jdk18on", "bcpkix-jdk18on", "bcutil-jdk18on")
                    ) {
                        useVersion("1.86")
                        because("Fix critical/high BouncyCastle <1.85 CVEs in AGP lint/UTP tooling")
                    }
                }
            }
        }
    }
}

tasks.register("clean", Delete::class) {
    delete(rootProject.layout.buildDirectory)
}
