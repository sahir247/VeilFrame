pluginManagement {
    // Resolve the pinned compiler plugin directly. This avoids a separate marker
    // request on rate-limited runners. The app inherits the root plugin version.
    resolutionStrategy {
        eachPlugin {
            if (requested.id.id == "org.jetbrains.kotlin.plugin.compose" && requested.version != null) {
                useModule("org.jetbrains.kotlin:compose-compiler-gradle-plugin:${requested.version}")
            }
        }
    }
    repositories {
        google()
        // Mirror Maven Central via Google's public cache in CI so Gradle plugin markers
        // (e.g. org.jetbrains.kotlin.plugin.compose:2.4.21) do not fail under shared-runner 429s.
        if (System.getenv("CI").equals("true", ignoreCase = true)) {
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        }
        mavenCentral()
        gradlePluginPortal()
    }
}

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
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        // CI uses Google's official Maven Central mirror for the entire Central
        // graph, including parent POMs and imported BOMs. A per-module allowlist
        // split that graph and repeatedly triggered canonical Central HTTP 429.
        // Google Android artifacts still resolve first; local resolution is unchanged.
        if (System.getenv("CI").equals("true", ignoreCase = true)) {
            maven { url = uri("https://maven-central.storage-download.googleapis.com/maven2/") }
        }
        mavenCentral()
    }
}

rootProject.name = "VeilFrame"
include(":app")
include(":opencv-sdk")
