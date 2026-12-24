plugins {
    id("com.android.application")
}

android {
    namespace = "com.restim.mobile"
    compileSdk = 36

    defaultConfig {
        applicationId = "com.restim.mobile"
        minSdk = 26
        targetSdk = 36
        versionCode = 1
        versionName = "1.0"
    }

    buildTypes {
        release {
            isMinifyEnabled = false
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

dependencies {
    // 仅用于 JVM 单元测试（对比原版 Python 参考数据）
    testImplementation("junit:junit:4.13.2")
}
