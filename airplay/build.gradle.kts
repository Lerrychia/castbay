import org.jetbrains.kotlin.gradle.dsl.JvmTarget

plugins {
    id("com.android.library")
}

android {
    namespace = "com.weenas.castbay.protocol"
    compileSdk = 37
    ndkVersion = "27.0.12077973"

    defaultConfig {
        minSdk = 21
        consumerProguardFiles("consumer-rules.pro")
        ndk {
            abiFilters += listOf("armeabi-v7a", "arm64-v8a")
        }
        externalNativeBuild {
            cmake {
                arguments += listOf(
                    "-DANDROID_STL=c++_shared",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"
                )
                cppFlags += listOf("-std=c++17", "-fvisibility=hidden")
            }
        }
    }

    externalNativeBuild {
        cmake {
            path = file("src/main/cpp/CMakeLists.txt")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

kotlin {
    compilerOptions { jvmTarget.set(JvmTarget.JVM_17) }
}

// OpenSSL's libcrypto for each ABI, built from source (third_party/openssl) before the native
// build links it; quick once built (see tools/build-openssl.sh). The script is POSIX-only
// (bash/perl/make/uname), so it runs on Linux and macOS; Windows consumes the prebuilt
// third_party/openssl-android artifacts instead, which checkOpenSsl validates.
val isWindows = System.getProperty("os.name").startsWith("Windows")
val buildOpenSsl = tasks.register<Exec>("buildOpenSsl") {
    onlyIf { !isWindows }
    val abis = android.defaultConfig.ndk.abiFilters.toList()
    val ndkDir = androidComponents.sdkComponents.ndkDirectory
    workingDir = rootDir
    doFirst { environment("ANDROID_NDK_ROOT", ndkDir.get().asFile.absolutePath) }
    commandLine(listOf("bash", "tools/build-openssl.sh") + abis)
}
// The prebuilt libcrypto.a each ABI needs; on Windows the build cannot produce it, so a missing
// one must fail here with a diagnosis instead of deep inside CMake.
val checkOpenSsl = tasks.register("checkOpenSsl") {
    dependsOn(buildOpenSsl)
    val abis = android.defaultConfig.ndk.abiFilters.toList()
    doLast {
        abis.forEach { abi ->
            val lib = rootDir.resolve("third_party/openssl-android/$abi/lib/libcrypto.a")
            if (!lib.isFile) {
                error(
                    "libcrypto.a for $abi is missing at $lib. Build it on Linux (CI) with " +
                        "tools/build-openssl.sh, or restore the prebuilt third_party/openssl-android; " +
                        "this Windows host does not run the OpenSSL build."
                )
            }
        }
    }
}
val applyUxPlayPatches = tasks.register<Exec>("applyUxPlayPatches") {
    workingDir = rootDir
    commandLine("python3", "tools/apply-uxplay-patches.py")
}
tasks.named("preBuild") { dependsOn(buildOpenSsl, applyUxPlayPatches) }
// The native build alone needs libcrypto; lint and manifest tasks must not fail on a Windows host
// that has no prebuilt artifacts, so the check gates CMake configuration, not every preBuild.
tasks.matching { it.name.startsWith("configureCMake") }.configureEach { dependsOn(checkOpenSsl) }
