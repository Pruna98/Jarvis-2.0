plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val store=providers.environmentVariable("JARVIS_KEYSTORE_FILE").orNull
val ciVersionCode=providers.environmentVariable("JARVIS_VERSION_CODE").orNull?.toIntOrNull()?.takeIf{it>0}?:4
android {
    namespace="com.jarvis.ai"
    compileSdk=36
    ndkVersion="29.0.14206865"
    defaultConfig { applicationId="com.jarvis.ai"; minSdk=33; targetSdk=36; versionCode=ciVersionCode; versionName="2.0.3"; externalNativeBuild { cmake { cppFlags += "-std=c++17" } }; ndk { abiFilters += listOf("arm64-v8a") } }
    signingConfigs { create("release") { if(!store.isNullOrBlank()){storeFile=file(store);storeType="PKCS12";storePassword=System.getenv("KEYSTORE_PASSWORD");keyAlias=System.getenv("KEY_ALIAS");keyPassword=System.getenv("KEY_PASSWORD")} } }
    buildTypes {
        getByName("debug") { applicationIdSuffix=".debug";versionNameSuffix="-debug" }
        getByName("release") { isMinifyEnabled=false;if(!store.isNullOrBlank()) signingConfig=signingConfigs.getByName("release") }
    }
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget="17" }
    externalNativeBuild { cmake { path=file("src/main/cpp/CMakeLists.txt"); version="3.31.6" } }
    packaging { jniLibs { useLegacyPackaging=true } }
}

dependencies {
    implementation(project(":llama-android"))
    implementation("androidx.work:work-runtime:2.11.0")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.10.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.json:json:20250107")
}
