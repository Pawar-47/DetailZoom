import java.net.HttpURLConnection
import java.net.URI
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

val ncnnVersion = "20250503"
val ncnnArchiveName = "ncnn-$ncnnVersion-android-vulkan"
val ncnnParentDir = layout.buildDirectory.dir("third_party")
val ncnnRootDir = layout.buildDirectory.dir("third_party/$ncnnArchiveName")

fun downloadWithRetry(url: String, dest: java.io.File) {
    dest.parentFile.mkdirs()
    var lastError: Exception? = null
    repeat(4) { attempt ->
        try {
            val connection = URI(url).toURL().openConnection() as HttpURLConnection
            connection.connectTimeout = 30_000
            connection.readTimeout = 180_000
            connection.instanceFollowRedirects = true
            connection.setRequestProperty("User-Agent", "DetailZoomGradleBuild")
            connection.inputStream.use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
            return
        } catch (e: Exception) {
            lastError = e
            Thread.sleep(2_000L * (attempt + 1))
        }
    }
    throw GradleException("Could not download $url", lastError)
}

val prepareNcnn by tasks.registering {
    description = "Downloads and extracts the pinned ncnn Android Vulkan prebuilt package."
    outputs.dir(ncnnRootDir)
    doLast {
        val root = ncnnRootDir.get().asFile
        val marker = java.io.File(root, "arm64-v8a/lib/cmake/ncnn/ncnnConfig.cmake")
        if (marker.exists()) return@doLast
        val parent = ncnnParentDir.get().asFile
        parent.mkdirs()
        val zip = java.io.File(parent, "$ncnnArchiveName.zip")
        if (!zip.exists() || zip.length() < 10_000_000L) {
            downloadWithRetry(
                "https://github.com/Tencent/ncnn/releases/download/$ncnnVersion/$ncnnArchiveName.zip",
                zip
            )
        }
        ZipFile(zip).use { archive ->
            archive.entries().asSequence().forEach { entry ->
                val target = java.io.File(parent, entry.name)
                if (!target.canonicalPath.startsWith(parent.canonicalPath + java.io.File.separator)) {
                    throw GradleException("Unsafe zip entry: ${entry.name}")
                }
                if (entry.isDirectory) {
                    target.mkdirs()
                } else {
                    target.parentFile.mkdirs()
                    archive.getInputStream(entry).use { input ->
                        target.outputStream().use { output -> input.copyTo(output) }
                    }
                }
            }
        }
        if (!marker.exists()) {
            throw GradleException("ncnn package did not contain the expected $ncnnArchiveName layout")
        }
    }
}

tasks.configureEach {
    if (name.startsWith("configureCMake") || name.startsWith("buildCMake") ||
        name.startsWith("externalNativeBuild")
    ) {
        dependsOn(prepareNcnn)
    }
}

android {
    namespace = "com.pawar47.detailzoom"
    compileSdk = 35
    ndkVersion = "27.2.12479018"

    defaultConfig {
        applicationId = "com.pawar47.detailzoom"
        minSdk = 29
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"
        ndk {
            abiFilters += listOf("arm64-v8a", "armeabi-v7a", "x86_64")
        }
        externalNativeBuild {
            cmake {
                cppFlags += listOf("-std=c++17", "-fexceptions", "-frtti")
                arguments += listOf(
                    "-DNCNN_ROOT=${ncnnRootDir.get().asFile.absolutePath}"
                )
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
            version = "3.22.1"
        }
    }

    buildTypes {
        debug {
            isMinifyEnabled = false
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    packaging {
        jniLibs {
            useLegacyPackaging = false
        }
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    implementation(libs.kotlinx.coroutines.android)
    debugImplementation(libs.androidx.compose.ui.tooling)
    testImplementation(libs.junit)
}
