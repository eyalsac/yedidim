plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
android {
    testOptions {
        unitTests.isIncludeAndroidResources = true
        unitTests.all {
            it.maxHeapSize = "600m"
            it.systemProperty("robolectric.dependency.repo.url", "https://repo.maven.apache.org/maven2")
            providers.environmentVariable("YD_ROBOLECTRIC_SDKS").orNull?.let { sdkDir ->
                it.systemProperty("robolectric.offline", "true")
                it.systemProperty("robolectric.dependency.dir", sdkDir)
            }
            it.testLogging.events("passed", "skipped", "failed")
            providers.environmentVariable("YD_SCREENSHOTS").orNull?.let { path -> it.systemProperty("yd.screens", path) }
        }
    }
    namespace = "il.yedidimfilter.app"
    compileSdk = 35
    defaultConfig {
        applicationId = "il.yedidimfilter.app"
        minSdk = 29
        targetSdk = 35
        versionCode = providers.environmentVariable("APP_VERSION_CODE").orNull?.toInt() ?: 102
        versionName = "1.1.${(versionCode ?: 102)-100}"
    }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    val key = System.getenv("SIGNING_STORE")
    if (key != null) {
        signingConfigs.create("localRelease") {
            storeFile = file(key)
            storePassword = checkNotNull(System.getenv("SIGNING_PASSWORD"))
            keyAlias = "yedidim-filter"
            keyPassword = storePassword
        }
    }
    buildTypes.getByName("release") { if (key != null) signingConfig = signingConfigs.getByName("localRelease") }
}
dependencies {
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.robolectric:robolectric:4.14.1")
}
