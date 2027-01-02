import java.net.URI
import java.security.MessageDigest
import javax.inject.Inject
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction


plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.kotlin.compose)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.google.devtools.ksp)
}

android {
  namespace = "com.xraypulse.app"
  // Compose 1.13.x (BOM 2026.12.00) and core-ktx 1.19 require compileSdk 37.
  compileSdk { version = release(37) }

  defaultConfig {
    applicationId = "com.xraypulse.app"
    minSdk = 24
    targetSdk = 36
    // One versionCode per CI run: every build installs as an update.
    versionCode = (System.getenv("GITHUB_RUN_NUMBER") ?: "1").toIntOrNull() ?: 1
    versionName = "1." + ((System.getenv("GITHUB_RUN_NUMBER") ?: "1").toIntOrNull() ?: 1)

    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
  }

  // ABI splits: one APK per ABI plus a universal fallback keeps the arm64
  // download small (libv2ray dominates APK size). All variants share one
  // versionCode: AGP 9 dropped the legacy per-output versionCode override,
  // and uniqueness only matters for store uploads, not sideloading.
  splits {
    abi {
      isEnable = true
      reset()
      include("arm64-v8a", "armeabi-v7a")
      isUniversalApk = true
    }
  }

  // Release signing reads credentials from environment variables.
  // Provide KEYSTORE_PATH, STORE_PASSWORD and KEY_PASSWORD when building release.
  signingConfigs {
    create("release") {
      val keystorePath = System.getenv("KEYSTORE_PATH") ?: "${rootDir}/my-upload-key.jks"
      storeFile = file(keystorePath)
      storePassword = System.getenv("STORE_PASSWORD")
      keyAlias = "upload"
      keyPassword = System.getenv("KEY_PASSWORD")
    }

  }

  buildTypes {
    release {
      isCrunchPngs = false
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }
    debug {
      // Uses the standard ~/.android/debug.keystore.
    }
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_11
    targetCompatibility = JavaVersion.VERSION_11
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }
  testOptions {
    unitTests {
      isIncludeAndroidResources = true
      all {
        it.systemProperty(
          "robolectric.dependency.repo.url",
          "https://maven-central.storage-download.googleapis.com/maven2"
        )
      }
    }
  }
  dependenciesInfo {
    includeInApk = false
    includeInBundle = true
  }
}

dependencies {
  val localLibV2ray = file("libs/libv2ray.aar")
  if (localLibV2ray.exists() && localLibV2ray.length() > 10_000_000L) {
    implementation(files(localLibV2ray))
  } else {
    implementation("com.github.2dust:libv2ray:26.11.9") {
      artifact {
        extension = "aar"
        type = "aar"
      }
    }
  }
  implementation(libs.hevtunnel)
  implementation(platform(libs.androidx.compose.bom))
  implementation(libs.androidx.activity.compose)
  // Replaced ~20 MB material-icons-extended with compact inline AppIcons
  implementation(libs.androidx.compose.material.icons.core)
  implementation(libs.androidx.compose.material3)
  implementation(libs.androidx.compose.material3.windowsize)
  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.graphics)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.datastore.preferences)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.navigation.compose)
  implementation(libs.androidx.profileinstaller)
  implementation(libs.androidx.room.ktx)
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.work.runtime.ktx)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.coroutines.core)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.okhttp)
  testImplementation(libs.androidx.compose.ui.test.junit4)
  testImplementation(libs.androidx.core)
  testImplementation(libs.androidx.junit)
  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  testImplementation(libs.robolectric)
  androidTestImplementation(platform(libs.androidx.compose.bom))
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  androidTestImplementation(libs.androidx.espresso.core)
  androidTestImplementation(libs.androidx.junit)
  androidTestImplementation(libs.androidx.runner)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
  debugImplementation(libs.androidx.compose.ui.tooling)
  "ksp"(libs.androidx.room.compiler)
}

// Geo routing databases (geoip.dat / geosite.dat) are fetched at build time
// instead of being committed, so local builds get the same assets CI had
// baked in. Downloads are checksum-verified against the publisher's
// sha256sum files. When the Go toolchain is present, geoip.dat is trimmed to
// the regions the app actually routes on (ru + private); trimming is
// fail-open: the full database is kept if the tool is missing or fails.
open class DownloadGeoAssetsTask : DefaultTask() {
    @get:Input
    val geoVersion: Property<String> = project.objects.property(String::class.java)

    @get:Input
    val geoTrimCommit: Property<String> = project.objects.property(String::class.java)

    @get:Input
    val geoBaseUrl: Property<String> = project.objects.property(String::class.java)

    @get:OutputDirectory
    val assetsDir: DirectoryProperty = project.objects.directoryProperty()

    @TaskAction
    fun download() {
        val dir = assetsDir.get().asFile
        dir.mkdirs()
        fun sha256(file: File): String =
            MessageDigest.getInstance("SHA-256").digest(file.readBytes())
                .joinToString("") { "%02x".format(it) }
        fun fetch(name: String, dest: File) {
            val conn = URI(geoBaseUrl.get() + "/" + name).toURL().openConnection()
            conn.connectTimeout = 30_000
            conn.readTimeout = 120_000
            conn.getInputStream().use { input ->
                dest.outputStream().use { output -> input.copyTo(output) }
            }
        }
        for (name in listOf("geoip", "geosite")) {
            val dat = File(dir, "$name.dat")
            val sumFile = File.createTempFile("$name-", ".sha256sum")
            fetch("$name.dat", dat)
            fetch("$name.dat.sha256sum", sumFile)
            val expected = sumFile.readText().trim().split(Regex("\\s+")).first()
            val actual = sha256(dat)
            check(actual == expected) {
                "$name.dat checksum mismatch: expected $expected, got $actual"
            }
            logger.lifecycle("downloadGeoAssets: $name.dat verified (${dat.length()} bytes)")
        }

        val goAvailable = try {
            ProcessBuilder("go", "version").start().waitFor() == 0
        } catch (e: Exception) {
            false
        }
        if (goAvailable) {
            val trimmed = File(createTempDir(prefix = "geoip-trimmed"), "geoip.dat")
            val config = File.createTempFile("geoip-trim", ".json")
            config.writeText(
                """
                {
                  "input": [
                    {
                      "type": "v2rayGeoIPDat",
                      "action": "add",
                      "args": {
                        "uri": "${File(dir, "geoip.dat").absolutePath}",
                        "wantedList": ["ru", "private"]
                      }
                    }
                  ],
                  "output": [
                    {
                      "type": "v2rayGeoIPDat",
                      "action": "output",
                      "args": { "outputDir": "${trimmed.parentFile.absolutePath}", "outputName": "geoip.dat" }
                    }
                  ]
                }
                """.trimIndent()
            )
            val install = ProcessBuilder("go", "install", "github.com/v2fly/geoip@" + geoTrimCommit.get())
                .redirectErrorStream(true).start()
            install.waitFor()
            if (install.exitValue() == 0) {
                val gopath = ProcessBuilder("go", "env", "GOPATH").start()
                    .inputStream.readAllBytes().toString(Charsets.UTF_8).trim()
                val run = ProcessBuilder("$gopath/bin/geoip", "-c", config.absolutePath)
                    .redirectErrorStream(true).start()
                run.waitFor()
                if (run.exitValue() == 0 && trimmed.isFile && trimmed.length() > 0) {
                    trimmed.copyTo(File(dir, "geoip.dat"), overwrite = true)
                    logger.lifecycle("downloadGeoAssets: geoip.dat trimmed to ru+private")
                } else {
                    logger.lifecycle("downloadGeoAssets: geoip trimming failed; keeping the full database")
                }
            } else {
                logger.lifecycle("downloadGeoAssets: geoip tool install failed; keeping the full database")
            }
        } else {
            logger.lifecycle("downloadGeoAssets: go toolchain unavailable; keeping the full geoip database")
        }

        File(dir, "geo.sha256").writeText(
            listOf("geoip.dat", "geosite.dat").joinToString("\n") { name ->
                "${sha256(File(dir, name))}  $name"
            } + "\n"
        )
    }
}

val geoVersionPin = "202612062204"
val geoTrimPin = "dcb3001639b418c8cacbfb9a8b9422db12839cb7"
val geoBase = "https://github.com/Loyalsoldier/v2ray-rules-dat/releases/download/$geoVersionPin"

val downloadGeoAssets = tasks.register("downloadGeoAssets", DownloadGeoAssetsTask::class) {
    group = "build"
    description = "Downloads and verifies geoip/geosite databases into src/main/assets."
    geoVersion.set(geoVersionPin)
    geoTrimCommit.set(geoTrimPin)
    geoBaseUrl.set(geoBase)
    assetsDir.set(layout.projectDirectory.dir("src/main/assets"))
}

tasks.matching {
    (it.name.startsWith("merge") && it.name.endsWith("Assets")) ||
        it.name.contains("lintVital", ignoreCase = true)
}.configureEach {
    dependsOn(downloadGeoAssets)
}
