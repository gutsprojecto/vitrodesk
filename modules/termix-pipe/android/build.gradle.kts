plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "de.feldlicht.vitrodesk.pipe"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  defaultConfig { minSdk = 26 }
}

dependencies { testImplementation(libs.junit) }
