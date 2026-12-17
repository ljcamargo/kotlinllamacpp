import com.vanniktech.maven.publish.AndroidSingleVariantLibrary
import com.vanniktech.maven.publish.JavadocJar
import com.vanniktech.maven.publish.SourcesJar

plugins {
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.android.library)
    alias(libs.plugins.maven.publish) apply true
    alias(libs.plugins.gradleup.nmcp) apply true
}

mavenPublishing {
    configure(
        AndroidSingleVariantLibrary(
            javadocJar = JavadocJar.Javadoc(),
            sourcesJar = SourcesJar.Sources(),
            variant = "release",
        )
    )
}

signing {
    useGpgCmd()
}

// Hook signing into publications
publishing {
    publications {
        withType<MavenPublication> {
            signing.sign(this)
        }
    }
}

/**
 * ABIs to build the native library for.
 *
 * Override per-machine with `-PnativeArchitectures=arm64-v8a,x86_64` (or in
 * `gradle.properties`) to cut build time on a specific target.
 *
 * 64-bit ABIs get the accelerated `rnllama_v8*` / `rnllama_x86_64` targets from
 * CMakeLists.txt. 32-bit ABIs (armeabi-v7a, x86) fall back to the portable
 * generic `rnllama` target because ggml-cpu/arch only ships `arm` and `x86`
 * (64-bit) optimized sources.
 */
val nativeArchitectures: List<String> =
    (project.properties["nativeArchitectures"] as String?)
        ?.split(",")
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?: listOf("arm64-v8a", "armeabi-v7a", "x86_64", "x86")

/**
 * Guard: never publish a narrowed artifact.
 *
 * `-PnativeArchitectures=...` exists ONLY as a local build-time shortcut. It
 * also filters `abiFilters`, so passing it to a publish/sign invocation ships an
 * AAR that is missing ABIs -- which is exactly how 0.5.0 was released with only
 * arm64-v8a (it was published with `-PnativeArchitectures=arm64-v8a`).
 *
 * Rather than rely on remembering to drop the flag, fail loudly: a publishing
 * task requires the full default ABI set.
 */
val isPublishing = gradle.startParameter.taskNames.any {
    val n = it.lowercase()
    n.contains("publish") || n.contains("mavencentral") || n.contains("nmcp")
}
if (isPublishing && project.properties["nativeArchitectures"] != null) {
    throw GradleException(
        "Refusing to publish with -PnativeArchitectures overridden." +
        " That property filters abiFilters and would ship an AAR missing ABIs" +
        " (0.5.0 shipped arm64-v8a only for exactly this reason)." +
        " Run the publish without the flag so all ABIs are included."
    )
}

android {
    namespace = "org.nehuatl.llamacpp"
    compileSdk = 36
    ndkVersion = "30.0.14904198"

    defaultConfig {
        minSdk = 24

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        consumerProguardFiles("consumer-rules.pro")
        externalNativeBuild {
            cmake {
                abiFilters(*nativeArchitectures.toTypedArray())
                arguments += listOf(
                    "-DLLAMA_BUILD_COMMON=ON",
                    "-DCMAKE_BUILD_TYPE=Release"
                )
                cppFlags("")
            }
        }
        ndk {
            //noinspection ChromeOsAbiSupport
            abiFilters.addAll(nativeArchitectures)
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }
    externalNativeBuild {
        cmake {
            path("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_11
        targetCompatibility = JavaVersion.VERSION_11
    }
    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_11)
        }
    }
}

dependencies {

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)
    testImplementation(libs.junit)
    androidTestImplementation(libs.androidx.junit)
    androidTestImplementation(libs.androidx.espresso.core)
}