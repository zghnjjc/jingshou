import java.util.Properties
import java.security.KeyStore
import java.security.cert.X509Certificate

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

/**
 * 发布签名配置。
 *
 * 正式发布缺少有效密钥时必须失败；本地压缩自测使用 localTest 构建类型。
 * 生成方式见 README 的「发布」一节。
 */
val keystorePropertiesFile = rootProject.file("keystore.properties")
val keystoreProperties = Properties().apply {
    if (keystorePropertiesFile.exists()) {
        keystorePropertiesFile.inputStream().use { load(it) }
    }
}
val requiredSigningFields = listOf("storeFile", "storePassword", "keyAlias", "keyPassword")
val signingFieldsPresent = requiredSigningFields.all { !keystoreProperties.getProperty(it).isNullOrBlank() }

val validateReleaseSigning = tasks.register("validateReleaseSigning") {
    group = "verification"
    description = "Reject missing, incomplete, or Android debug release signing credentials."
    doLast {
        check(keystorePropertiesFile.exists() && signingFieldsPresent) {
            "正式发布需要完整的 keystore.properties；本地自测请运行 :app:assembleLocalTest。"
        }
        val signingFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
        check(signingFile.isFile) { "正式发布的密钥文件不存在。" }
        val alias = keystoreProperties.getProperty("keyAlias")
        val keyStore = KeyStore.getInstance(signingFile, keystoreProperties.getProperty("storePassword").toCharArray())
        val certificate = keyStore.getCertificate(alias) as? X509Certificate
        check(certificate != null && keyStore.isKeyEntry(alias)) { "正式发布的签名别名不是有效私钥。" }
        check(!alias.equals("androiddebugkey", true) && !certificate.subjectX500Principal.name.contains("CN=Android Debug", true)) {
            "正式发布不能使用 Android debug 密钥；本地自测请运行 :app:assembleLocalTest。"
        }
    }
}

tasks.configureEach {
    if (name.matches(Regex("(assemble|bundle|package|install|validateSigning)Release(?:Bundle)?"))) {
        dependsOn(validateReleaseSigning)
    }
}

android {
    namespace = "com.jingshu.adguard"
    compileSdk = 36
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "com.jingshu.adguard"
        minSdk = 26
        targetSdk = 36
        versionCode = 5
        versionName = "0.1.0"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    }

    signingConfigs {
        if (signingFieldsPresent) {
            create("release") {
                storeFile = rootProject.file(keystoreProperties.getProperty("storeFile"))
                storePassword = keystoreProperties.getProperty("storePassword")
                keyAlias = keystoreProperties.getProperty("keyAlias")
                keyPassword = keystoreProperties.getProperty("keyPassword")
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
        create("localTest") {
            initWith(getByName("release"))
            signingConfig = signingConfigs.getByName("debug")
            applicationIdSuffix = ".localtest"
            versionNameSuffix = "-localtest"
            resValue("string", "app_name", "净手（本地自测）")
            matchingFallbacks += "release"
        }
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    composeOptions {
        kotlinCompilerExtensionVersion = "1.5.14"
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
    }
}

dependencies {
    // AndroidX Core
    implementation("androidx.core:core-ktx:1.13.1")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.activity:activity-compose:1.9.2")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.6")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.8.6")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.8.6")

    // Compose
    implementation(platform("androidx.compose:compose-bom:2024.09.02"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    implementation("androidx.compose.material:material-icons-extended")
    debugImplementation("androidx.compose.ui:ui-tooling")

    // Room
    implementation("androidx.room:room-runtime:2.6.1")
    implementation("androidx.room:room-ktx:2.6.1")
    ksp("androidx.room:room-compiler:2.6.1")

    // DataStore
    implementation("androidx.datastore:datastore-preferences:1.1.1")

    // Coroutines
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.8.1")

    // Testing
    testImplementation("junit:junit:4.13.2")
    // 用 Gson 构造"声明为非空、运行时为 null"的规则对象，模拟不受信任的输入。
    testImplementation("com.google.code.gson:gson:2.13.2")
    androidTestImplementation("androidx.test.ext:junit:1.2.1")
    androidTestImplementation("androidx.test:runner:1.6.2")
}