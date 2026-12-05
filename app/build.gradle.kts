plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.kotlin.serialization)
}

android {
    namespace = "org.edustream.app"
    compileSdk = 35

    defaultConfig {
        applicationId = "org.edustream.app"
        minSdk = 26
        targetSdk = 35
        versionCode = 1
        versionName = "1.0.0"

        // ---- Connect to your API -------------------------------------------------------------------------------
        // Leave DEFAULT_API_BASE_URL empty to start in demo mode (built-in mock backend with simulated ads).
        // Everything here can also be changed at runtime: Settings > Developer options > API connection.
        buildConfigField("String", "DEFAULT_API_BASE_URL", "\"\"")              // e.g. "https://videos.example.org/api/v1/"
        buildConfigField("String", "DEFAULT_LIST_PATH", "\"videos\"")           // GET <base>/videos -> the key's videos
        buildConfigField("String", "DEFAULT_DETAIL_PATH", "\"videos/{id}\"")    // GET <base>/videos/{id} -> one video (optional)
        buildConfigField("String", "DEFAULT_KEY_HEADER", "\"X-API-Key\"")       // header that carries the student's key
        buildConfigField("String", "DEFAULT_KEY_PREFIX", "\"\"")                // e.g. "Bearer " for Authorization headers
        buildConfigField("String", "DEFAULT_KEY_QUERY_PARAM", "\"\"")           // set e.g. "api_key" to send it as ?api_key=
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            // Signed with the debug key so the release APK can be installed for internal testing.
            // Replace with your organisation's signing config before distributing.
            signingConfig = signingConfigs.getByName("debug")
        }
    }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
    }
    testOptions {
        unitTests.isReturnDefaultValues = true
    }
    packaging {
        resources {
            excludes += "/META-INF/{AL2.0,LGPL2.1}"
        }
    }
}

dependencies {
    // The ad blocker. To remove it: delete this line, the :adguard module and the lines marked "AdGuard" in the app.
    implementation(project(":adguard"))

    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.activity.compose)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.lifecycle.viewmodel.compose)
    implementation(libs.androidx.lifecycle.process)
    implementation(libs.androidx.navigation.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.compose.ui)
    implementation(libs.androidx.compose.ui.graphics)
    implementation(libs.androidx.compose.ui.tooling.preview)
    implementation(libs.androidx.compose.foundation)
    implementation(libs.androidx.compose.material3)
    implementation(libs.androidx.compose.material.icons.extended)
    debugImplementation(libs.androidx.compose.ui.tooling)

    implementation(libs.media3.common)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.exoplayer.hls)
    implementation(libs.media3.exoplayer.dash)
    implementation(libs.media3.datasource.okhttp)
    implementation(libs.media3.session)
    implementation(libs.media3.ui)

    implementation(libs.okhttp)
    implementation(libs.coil.compose)
    implementation(libs.kotlinx.coroutines.android)
    implementation(libs.kotlinx.serialization.json)

    testImplementation(libs.junit)
}
