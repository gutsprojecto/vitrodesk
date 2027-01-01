plugins {
  alias(libs.plugins.android.app) apply false
  alias(libs.plugins.android.library) apply false
  // AGP compiles Kotlin itself; this only picks the version it uses.
  alias(libs.plugins.kotlin) apply false
  alias(libs.plugins.compose) apply false
  alias(libs.plugins.serialization) apply false
}
