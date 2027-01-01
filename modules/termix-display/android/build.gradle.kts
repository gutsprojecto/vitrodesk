plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "de.feldlicht.vitrodesk.display"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  defaultConfig { minSdk = 26 }
}

dependencies { testImplementation(libs.junit) }
