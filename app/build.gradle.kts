plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlin.kapt")
}
android {
    namespace = "com.davoyans.rawflow"
    compileSdk = 35
    defaultConfig {
        applicationId = "com.davoyans.rawflow"
        minSdk = 31
        targetSdk = 35
        versionCode = 41
        versionName = "0.5.18"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        ndk { abiFilters += "arm64-v8a" }
    }
    // Preview builds use the local debug key; configure a private signing key for production.
    buildTypes { release {
        signingConfig = signingConfigs.getByName("debug")
        // Removes unused code: the debug APK carries about 33 MB of it.
        isMinifyEnabled = true
        isShrinkResources = true
        proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
    } }
    buildFeatures { compose = true }
    providers.gradleProperty("rawflowPrivateFixtures").orNull?.let { sourceSets.getByName("androidTest").assets.srcDir(it) }
    testOptions.managedDevices.localDevices.maybeCreate("rawflowTest").apply {
        device = "Pixel 2"
        apiLevel = 34
        systemImageSource = "google"
    }
    // Compressed inside the APK: about half the download, and below GitHub's 100 MB limit for one file.
    packaging { jniLibs { useLegacyPackaging = true }; dex { useLegacyPackaging = true } }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }

}
dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.activity:activity-compose:1.9.3")
    implementation("androidx.compose.ui:ui:1.7.6")
    implementation("androidx.compose.foundation:foundation:1.7.6")
    implementation("androidx.compose.material3:material3:1.3.1")
    implementation("androidx.work:work-runtime-ktx:2.10.1")
    implementation("androidx.room:room-runtime:2.8.4")
    implementation("androidx.room:room-ktx:2.8.4")
    kapt("androidx.room:room-compiler:2.8.4")
    kapt("org.jetbrains.kotlin:kotlin-metadata-jvm:2.4.0")
    implementation("androidx.exifinterface:exifinterface:1.3.6")
    implementation("com.google.ai.edge.litertlm:litertlm-android:0.20.0")
    // Bundled on-device models: face outlines and person mask. No model download, photos stay on the phone.
    implementation("com.google.mlkit:face-detection:16.1.7")
    implementation("com.google.mlkit:segmentation-selfie:16.0.0-beta6")
    // Tells animals from other subjects; the same models as in Smart Cam.
    implementation("com.google.mlkit:object-detection:17.0.2")
    implementation("com.google.mlkit:image-labeling:17.0.9")
    testImplementation("junit:junit:4.13.2")
    debugImplementation("androidx.compose.ui:ui-test-manifest:1.7.6")
    androidTestImplementation("androidx.compose.ui:ui-test-junit4:1.7.6")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
    androidTestImplementation("androidx.work:work-testing:2.10.1")
}

kotlin { compilerOptions { jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17) } }
