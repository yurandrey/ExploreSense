import org.gradle.api.initialization.resolve.RepositoriesMode
import java.net.URI

pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.PREFER_SETTINGS)
    repositories {
        google()
        // The large, pinned Robolectric native test runtime is repeatedly rate-limited
        // by Maven Central on CI. Use its documented Google Cloud mirror for this
        // module only; all other dependencies keep the existing repository order.
        maven {
            name = "MavenCentralRobolectricRuntimeMirror"
            url = URI("https://maven-central.storage-download.googleapis.com/maven2/")
            content { includeModule("org.robolectric", "nativeruntime-dist-compat") }
        }
        mavenCentral()
        maven { url = URI("https://www.jitpack.io") } // MPAndroidChart
    }
}
rootProject.name = "CoMaps"
include(":app")
include(":sdk")
include(":jndcrash")
project(":jndcrash").projectDir = file("../3party/jndcrash")
