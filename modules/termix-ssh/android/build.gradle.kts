plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "de.feldlicht.vitrodesk.engine"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  defaultConfig { minSdk = 26 }
}

dependencies {
  api(libs.coroutines)
  implementation(variantOf(libs.jna) { artifactType("aar") })
}
