plugins {
    alias(libs.plugins.android.library)
}
android {
    namespace = "com.rishitgoklani.hermes_front_mobile.feature.vscreen"
    compileSdk { version = release(37) }
    defaultConfig { minSdk = 24 }
    testOptions { unitTests.isIncludeAndroidResources = true }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
}
dependencies {
    implementation(project(":core:domain"))
    implementation(libs.kotlinx.coroutines.android)
    testImplementation(libs.junit)
    testImplementation(libs.robolectric)
    testImplementation(libs.androidx.test.core)
}

// /tmp can be full on the dev machine; tests (Robolectric, temp files) use a folder inside the build dir instead.
tasks.withType<Test>().configureEach {
    val tmp = layout.buildDirectory.dir("test-tmp").get().asFile
    doFirst { tmp.mkdirs() }
    systemProperty("java.io.tmpdir", tmp.path)
}
