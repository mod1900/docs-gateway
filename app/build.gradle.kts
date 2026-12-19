import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.util.Properties

// 签名信息只从本机 local.properties 或环境变量读取，不写进源码仓库。
// local.properties 键名：docsgateway.storeFile / storePassword / keyAlias / keyPassword
val localProps = Properties().apply {
    val file = rootProject.file("local.properties")
    if (file.isFile) file.inputStream().use { load(it) }
}

fun signingValue(key: String, env: String): String? =
    localProps.getProperty(key)?.trim()?.takeIf { it.isNotEmpty() }
        ?: System.getenv(env)?.trim()?.takeIf { it.isNotEmpty() }

val signingStoreFile: java.io.File? = signingValue("docsgateway.storeFile", "DOCS_GATEWAY_STORE_FILE")?.let { file(it) }
val signingStorePassword: String? = signingValue("docsgateway.storePassword", "DOCS_GATEWAY_STORE_PASSWORD")
val signingKeyAlias: String? = signingValue("docsgateway.keyAlias", "DOCS_GATEWAY_KEY_ALIAS")
val signingKeyPassword: String? = signingValue("docsgateway.keyPassword", "DOCS_GATEWAY_KEY_PASSWORD")
val hasReleaseSigning: Boolean = signingStoreFile != null && signingStoreFile.isFile &&
    signingStorePassword != null && signingKeyAlias != null && signingKeyPassword != null

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
}

android {
    namespace = "com.tdocs.gateway"
    compileSdk = 34
    buildToolsVersion = "34.0.0"

    defaultConfig {
        applicationId = "com.tdocs.gateway"
        minSdk = 26
        targetSdk = 34
        versionCode = 7
        versionName = "1.0.6"
        resourceConfigurations += listOf("zh", "en")
    }

    buildFeatures {
        buildConfig = true
    }

    signingConfigs {
        if (hasReleaseSigning && signingStoreFile != null && signingStorePassword != null &&
            signingKeyAlias != null && signingKeyPassword != null
        ) {
            create("release") {
                storeFile = signingStoreFile
                storePassword = signingStorePassword
                keyAlias = signingKeyAlias
                keyPassword = signingKeyPassword
                enableV1Signing = true
                enableV2Signing = true
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
            signingConfigs.findByName("release")?.let { signingConfig = it }
        }
        debug {
            applicationIdSuffix = ".debug"
            versionNameSuffix = "-debug"
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    packaging {
        resources.excludes += setOf(
            "META-INF/DEPENDENCIES",
            "META-INF/LICENSE*",
            "META-INF/NOTICE*",
            "META-INF/*.kotlin_module",
            "META-INF/*.SF",
            "META-INF/*.RSA",
            "META-INF/*.DSA",
            "META-INF/MANIFEST.MF",
            "kotlin/**",
            "kotlin-tooling-metadata.json",
            "DebugProbesKt.bin",
        )
    }

    lint {
        abortOnError = false
        checkReleaseBuilds = false
    }

    testOptions {
        unitTests.isIncludeAndroidResources = false
    }
}

kotlin {
    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

dependencies {
    testImplementation("junit:junit:4.13.2")
}
