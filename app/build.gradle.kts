plugins {
    id("com.android.application")
}

android {
    namespace = "com.amity.app"
    compileSdk {
        version = release(36) {
            minorApiLevel = 1
        }
    }

    defaultConfig {
        applicationId = "com.amity.app"
        minSdk = 28
        targetSdk = 36
        versionCode = 10
        versionName = "0.2.0-alpha.9"
        ndk {
            abiFilters += "arm64-v8a"
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = false
            // Alpha builds are debug-signed. Wire a real keystore through CI secrets
            // before distributing outside the project's Releases page.
            signingConfig = signingConfigs.getByName("debug")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        jniLibs {
            // QEMU is shipped as libqemu-system-aarch64.so so Android extracts it
            // into nativeLibraryDir with an executable SELinux label.
            useLegacyPackaging = true
            keepDebugSymbols += "**/libqemu-system-aarch64.so"
        }
    }

    testOptions {
        unitTests.isReturnDefaultValues = true
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }
}

dependencies {
    implementation("org.apache.commons:commons-compress:1.27.1")
    implementation("commons-io:commons-io:2.17.0")
    testImplementation("junit:junit:4.13.2")
}
