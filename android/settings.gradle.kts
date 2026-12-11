pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}

buildscript {
    repositories {
        google()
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
        // CI resolves the observed rate-limited artifacts through Google's
        // public Maven Central mirror first. Keep the filter narrow; unrelated
        // app dependencies and local developer repository selection are unchanged.
        if (System.getenv("CI").equals("true", ignoreCase = true)) {
            maven {
                url = uri("https://maven-central.storage-download.googleapis.com/maven2/")
                content {
                    includeGroup("org.robolectric")
                    // Robolectric imports this BOM while parsing its POM.
                    // Route the whole Bouncy Castle family consistently, including BOMs.
                    includeGroup("org.bouncycastle")
                    includeModule("com.knuddels", "jtokkit")
                    // Connected CI's unit-test classpath was rate-limited
                    // while downloading these pinned transitive JARs.
                    includeGroup("org.ow2.asm")
                    // ASM's parent POM is in a different group; canonical
                    // Central returned HTTP 429 resolving org.ow2:ow2:1.5.1.
                    includeModule("org.ow2", "ow2")
                    includeGroup("org.jetbrains.kotlinx")
                    includeGroup("com.google.guava")
                    // Guava/listenablefuture parent POM resolution also needs the
                    // mirror: the canonical endpoint returned 429 on all four tries.
                    includeModule("org.sonatype.oss", "oss-parent")
                    includeGroup("com.google.errorprone")
                    includeGroup("com.google.auto.value")
                    // AutoValue inherits this parent POM outside its own group.
                    // Canonical Maven Central returned HTTP 429 on all four CI attempts.
                    includeModule("com.google.auto", "auto-parent")
                    // OpenCV application validation hit Central HTTP 429 on the pinned annotation JAR.
                    includeModule("javax.annotation", "javax.annotation-api")
                    includeGroup("org.hamcrest")
                    includeModule("junit", "junit")
                    includeModule("org.json", "json")
                    includeModule("org.jspecify", "jspecify")
                    includeModule("com.almworks.sqlite4java", "sqlite4java")
                    includeModule("com.ibm.icu", "icu4j")
                }
            }
        }
        google()
        mavenCentral()
    }
}

rootProject.name = "VeilFrame"
include(":app")
include(":opencv-sdk")
