plugins { id("com.android.application") }

android {
    namespace = "dev.david.xpad"
    compileSdk = 37
    defaultConfig {
        applicationId = "dev.david.xpad"
        minSdk = 28          // BluetoothHidDevice
        targetSdk = 37
        versionCode = 6
        versionName = "0.6"
    }
    buildTypes {
        // personal sideload: signed with the local debug key, not debuggable
        release { signingConfig = signingConfigs.getByName("debug") }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}
