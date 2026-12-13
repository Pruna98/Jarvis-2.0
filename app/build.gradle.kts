plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }
val store=providers.environmentVariable("JARVIS_KEYSTORE_FILE").orNull
android {
    namespace="com.jarvis.ai"
    compileSdk=36
    defaultConfig { applicationId="com.jarvis.ai"; minSdk=26; targetSdk=36; versionCode=2; versionName="2.0.1" }
    signingConfigs { create("release") { if(!store.isNullOrBlank()){storeFile=file(store);storeType="PKCS12";storePassword=System.getenv("KEYSTORE_PASSWORD");keyAlias=System.getenv("KEY_ALIAS");keyPassword=System.getenv("KEY_PASSWORD")} } }
    buildTypes {
        getByName("debug") { applicationIdSuffix=".debug";versionNameSuffix="-debug" }
        getByName("release") { isMinifyEnabled=false;if(!store.isNullOrBlank()) signingConfig=signingConfigs.getByName("release") }
    }
    compileOptions { sourceCompatibility=JavaVersion.VERSION_17;targetCompatibility=JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget="17" }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
