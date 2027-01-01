plugins {
  alias(libs.plugins.android.library)
}

android {
  namespace = "de.feldlicht.vitrodesk.terminal"
  compileSdk { version = release(37) { minorApiLevel = 2 } }
  ndkVersion = "27.1.12297006"
  defaultConfig {
    minSdk = 26
    ndk { abiFilters += providers.gradleProperty("vitrodesk.abis").get().split(",") }
    externalNativeBuild { cmake { arguments += "-DANDROID_STL=c++_static" } }
  }
  externalNativeBuild { cmake { path = file("CMakeLists.txt") } }
  // Symbols Nerd Font Mono, the fallback for private use glyphs.
  sourceSets.getByName("main").assets.srcDir("vendor/fonts")
}

dependencies {
  api(project(":termix-pipe"))
  testImplementation(libs.junit)
}
