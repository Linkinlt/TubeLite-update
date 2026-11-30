// "Gói YouTube" cho mkodi: 1 file APK nhỏ chỉ chứa NewPipeExtractor + lớp mkodiyt.Bridge.
// mkodi tự tải file này về và chạy bên trong mkodi (không cài như app).
plugins { id("com.android.application") }

val extractorVersion: String = (project.findProperty("extractorVersion") as String?) ?: "v0.27.0"
val pluginVersion: Int = ((project.findProperty("pluginVersion") as String?) ?: "1").toInt()

android {
    namespace = "mkodiyt"
    compileSdk = 34
    defaultConfig {
        applicationId = "mkodiyt.plugin"
        minSdk = 21
        targetSdk = 34
        versionCode = pluginVersion
        versionName = "$pluginVersion"
    }
    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        isCoreLibraryDesugaringEnabled = true
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    packaging {
        resources {
            excludes += listOf("META-INF/**", "**/*.kotlin_module", "**/*.version")
        }
    }
    lint { abortOnError = false; checkReleaseBuilds = false }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs_nio:2.1.5")
    implementation("com.github.TeamNewPipe:NewPipeExtractor:$extractorVersion")
}
