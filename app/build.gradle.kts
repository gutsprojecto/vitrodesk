import java.util.Properties

plugins {
  alias(libs.plugins.android.app)
  alias(libs.plugins.compose)
  alias(libs.plugins.serialization)
}

// The key of the released app lies outside this folder. Without it a release build has the debug key.
val own = providers.gradleProperty("vitrodesk.signing").orNull?.let { path -> Properties().apply { file(path).reader().use(::load) } }

android {
  namespace = "de.feldlicht.vitrodesk"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  defaultConfig {
    applicationId = "de.feldlicht.vitrodesk"
    minSdk = 26
    targetSdk = 36
    versionCode = 30903
    versionName = "0.9.3"
    manifestPlaceholders["appLabel"] = "VitroDesk"
    ndk { abiFilters += providers.gradleProperty("vitrodesk.abis").get().split(",") }
  }
  signingConfigs {
    getByName("debug") {
      storeFile = rootProject.file("debug.keystore")
      storePassword = "android"
      keyAlias = "androiddebugkey"
      keyPassword = "android"
    }
    if (own != null) create("own") {
      storeFile = file(own.getProperty("storeFile"))
      storePassword = own.getProperty("password")
      keyAlias = own.getProperty("keyAlias")
      keyPassword = own.getProperty("password")
    }
  }
  buildTypes {
    release {
      signingConfig = signingConfigs.getByName(if (own != null) "own" else "debug")
      isMinifyEnabled = true
      isShrinkResources = true
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }
  buildFeatures { compose = true }
  androidResources { localeFilters += listOf("en", "de") }
  packaging { resources.excludes += "/META-INF/{AL2.0,LGPL2.1}" }
}

dependencies {
  implementation(project(":termix-ssh"))
  implementation(project(":termix-terminal"))
  implementation(project(":termix-display"))
  implementation(platform(libs.compose.bom))
  implementation(libs.compose.ui)
  implementation(libs.compose.foundation)
  implementation(libs.activity.compose)
  implementation(libs.core.ktx)
  implementation(libs.core.splash)
  implementation(libs.lifecycle.compose)
  implementation(libs.coroutines)
  implementation(libs.serialization)
  implementation(libs.sqlcipher)
  implementation(libs.sqlite)
  testImplementation(libs.junit)
}
