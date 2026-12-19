plugins {
  alias(libs.plugins.android.application)
  alias(libs.plugins.compose.compiler)
  alias(libs.plugins.kotlin.serialization)
  alias(libs.plugins.ksp)
}

android {
  namespace = "com.yousheng.live"
  compileSdk = 36

  defaultConfig {
    applicationId = "com.yousheng.live"
    minSdk = 31
    targetSdk = 36
    versionCode = 1
    versionName = "0.1.0"
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    ndk {
      // 只保留目标手机 ABI（一加 Ace 3 / Ace 3 Pro 均为 arm64）；AGP 9 已移除 packaging.jniLibs.includes
      abiFilters += "arm64-v8a"
    }
  }

  // Debug 包名加 .debug 后缀，便于与正式包同机共存、分别 dumpsys meminfo。
  buildTypes {
    debug {
      applicationIdSuffix = ".debug"
      versionNameSuffix = "-probe"
      isDebuggable = true
    }
    release {
      // 家庭自用：正式包先用本机 debug keystore 签名，保证可直接安装；日后换正式 keystore 只需在此替换。
      // 注意：签名一旦用于已安装的正式包就不能再换，否则无法覆盖升级。
      signingConfig = signingConfigs.getByName("debug")
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    }
  }

  compileOptions {
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  kotlin {
    compilerOptions {
      jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    }
  }
  buildFeatures {
    compose = true
    buildConfig = true
  }

  lint {
    // Media3 的 MediaSessionService / MediaSession / MediaController 等整体标 @UnstableApi；版本锁定 1.11，项目级 opt-in。
    disable += "UnsafeOptInUsageError"
  }

  packaging {
    resources {
      excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
    jniLibs {
      useLegacyPackaging = false
    }
  }
}

// Room schema 导出目录（数据库迁移与备份版本化的依据，见 ADR 0003）
ksp {
  arg("room.schemaLocation", "$projectDir/schemas")
}

// 不使用 jvmToolchain（Gradle 9 无法探测 Android Studio JBR）；JDK 由 gradle.properties 的 org.gradle.java.home 指定，
// Kotlin jvmTarget 跟随 compileOptions 的 Java 21。

dependencies {
  val composeBom = platform(libs.androidx.compose.bom)
  implementation(composeBom)
  androidTestImplementation(composeBom)

  implementation(libs.androidx.core.ktx)
  implementation(libs.androidx.lifecycle.runtime.ktx)
  implementation(libs.androidx.lifecycle.runtime.compose)
  implementation(libs.androidx.lifecycle.viewmodel.compose)
  implementation(libs.androidx.lifecycle.service)
  implementation(libs.androidx.activity.compose)
  implementation(libs.kotlinx.coroutines.android)
  implementation(libs.kotlinx.serialization.json)
  implementation(libs.androidx.documentfile)

  implementation(libs.androidx.compose.ui)
  implementation(libs.androidx.compose.ui.tooling.preview)
  implementation(libs.androidx.compose.material3)
  implementation("androidx.compose.material:material-icons-extended")
  debugImplementation(libs.androidx.compose.ui.tooling)

  implementation(libs.androidx.navigation3.runtime)
  implementation(libs.androidx.navigation3.ui)
  implementation(libs.androidx.lifecycle.viewmodel.navigation3)

  // 阶段 00：Media3 后台播放 + 统一音频焦点
  implementation(libs.media3.exoplayer)
  implementation(libs.media3.session)
  implementation(libs.media3.common)

  // sherpa-onnx：离线 TTS(Kokoro) / ASR(SenseVoice)，AAR 来自 GitHub Releases v2.0.4，非 Maven
  implementation(files("libs/sherpa-onnx-2.0.4.aar"))

  // 阶段 01：素材/节目/队列/缓存持久化（Room）与偏好（DataStore）
  implementation(libs.androidx.room.runtime)
  implementation(libs.androidx.room.ktx)
  ksp(libs.androidx.room.compiler)
  implementation(libs.androidx.datastore.preferences)

  testImplementation(libs.junit)
  testImplementation(libs.kotlinx.coroutines.test)
  androidTestImplementation(libs.androidx.test.core)
  androidTestImplementation(libs.androidx.test.ext.junit)
  androidTestImplementation(libs.androidx.test.runner)
  androidTestImplementation(libs.androidx.test.espresso.core)
  androidTestImplementation(libs.androidx.compose.ui.test.junit4)
  debugImplementation(libs.androidx.compose.ui.test.manifest)
}