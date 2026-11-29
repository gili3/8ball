plugins { id("com.android.application") }

android {
  namespace = "com.gili.billiards"
  compileSdk = 37
  defaultConfig {
    applicationId = "com.gili.billiards"
    minSdk = 26
    targetSdk = 37
    versionCode = 3
    versionName = "3.0"
  }
  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_17
    targetCompatibility = JavaVersion.VERSION_17
  }
}

kotlin {
  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
  }
}
