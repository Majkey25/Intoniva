plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
}

val distributionChannel = providers.gradleProperty("distributionChannel").orNull
require(distributionChannel == null || distributionChannel in setOf("play", "github")) {
    "distributionChannel must be play or github"
}
val donationUrl = "https://www.buymeacoffee.com/majkey"
val playPoliciesUrl = "https://majkey25.github.io/Intoniva/play/"
val githubPoliciesUrl = "https://majkey25.github.io/Intoniva/legal/"

val releaseStorePath = providers.environmentVariable("TUNEITALL_KEYSTORE_PATH").orNull
val releaseStorePassword = providers.environmentVariable("TUNEITALL_KEYSTORE_PASSWORD").orNull
val releaseKeyAlias = providers.environmentVariable("TUNEITALL_KEY_ALIAS").orNull
val releaseKeyPassword = providers.environmentVariable("TUNEITALL_KEY_PASSWORD").orNull
val previewStorePath = providers.environmentVariable("TUNEITALL_PREVIEW_KEYSTORE_PATH").orNull
val releaseSigningValues = listOf(
    releaseStorePath,
    releaseStorePassword,
    releaseKeyAlias,
    releaseKeyPassword,
)
val releaseSigningEnabled = releaseSigningValues.all { !it.isNullOrBlank() }
require(releaseSigningValues.none { !it.isNullOrBlank() } || releaseSigningEnabled) {
    "Set all TuneItAll release signing environment variables or none of them"
}

android {
    ndkVersion = "28.2.13676358"
    namespace = "com.tuneitall.tuner"
    compileSdk {
        version = release(37) { minorApiLevel = 1 }
    }

    defaultConfig {
        applicationId = "com.tuneitall.tuner"
        minSdk = 26
        targetSdk = 36
        versionCode = 65
        versionName = "0.8.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"${distributionChannel ?: "play"}\"")
        buildConfigField("String", "SUPPORT_URL", "\"${if (distributionChannel == "github") donationUrl else ""}\"")
        buildConfigField("String", "POLICIES_URL", "\"${if (distributionChannel == "github") githubPoliciesUrl else playPoliciesUrl}\"")
    }

    signingConfigs {
        if (!previewStorePath.isNullOrBlank()) {
            getByName("debug") {
                storeFile = file(previewStorePath)
                storePassword = "android"
                keyAlias = "androiddebugkey"
                keyPassword = "android"
            }
        }
        if (releaseSigningEnabled) {
            create("release") {
                storeFile = file(requireNotNull(releaseStorePath))
                storePassword = requireNotNull(releaseStorePassword)
                keyAlias = requireNotNull(releaseKeyAlias)
                keyPassword = requireNotNull(releaseKeyPassword)
            }
        }
    }

    buildTypes {
        debug {
            buildConfigField("String", "DISTRIBUTION_CHANNEL", "\"${distributionChannel ?: "github"}\"")
            buildConfigField("String", "SUPPORT_URL", "\"${if (distributionChannel == "play") "" else donationUrl}\"")
            buildConfigField("String", "POLICIES_URL", "\"${if (distributionChannel == "play") playPoliciesUrl else githubPoliciesUrl}\"")
        }
        create("qa") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".qa"
            versionNameSuffix = "-qa"
            matchingFallbacks += listOf("debug")
        }
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            optimization.keepRules { ignoreFrom("androidx.graphics:graphics-path") }
            if (releaseSigningEnabled) signingConfig = signingConfigs.getByName("release")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro",
            )
        }
    }
    testBuildType = "qa"
    sourceSets.getByName("androidTest").resources.srcDir("src/test/resources")

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
        buildConfig = true
    }

    bundle {
        language {
            enableSplit = false
        }
    }

    packaging {
        resources.excludes += "/META-INF/{AL2.0,LGPL2.1}"
    }
}

androidComponents.onVariants(androidComponents.selector().withBuildType("release")) {
    // Release verification rejects surviving graphics-path code before this unused JNI library can ship.
    it.packaging.jniLibs.excludes.add("**/libandroidx.graphics.path.so")
}

tasks.configureEach {
    if (name == "packageReleaseBundle" && distributionChannel == "github") {
        doFirst { error("Google Play bundles must use distributionChannel=play") }
    }
}

kotlin {
    jvmToolchain(17)
}

val bloodJni = layout.buildDirectory.dir("generated/blood/jniLibs")
val ndkHome = androidComponents.sdkComponents.ndkDirectory
val buildBlood = tasks.register<Exec>("buildBlood") {
    val script = rootProject.file("tools/build-blood.py")
    val python = if (System.getProperty("os.name").startsWith("Windows")) "python" else "python3"
    inputs.file(script)
    inputs.files(rootProject.fileTree("blood") { include("*.blood", "*.c", "*.h") })
    inputs.property("ndkVersion", android.ndkVersion)
    outputs.dir(bloodJni)
    commandLine(python, script, "intoniva", ndkHome.get(), bloodJni.get())
}
android.sourceSets.getByName("main").jniLibs.directories.add(bloodJni.get().asFile.absolutePath)
tasks.named("preBuild") { dependsOn(buildBlood) }

dependencies {
    implementation("com.google.android.play:age-signals:0.0.6")
    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.activity:activity-compose:1.13.1")
    implementation("androidx.lifecycle:lifecycle-runtime-compose:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-compose:2.11.1")

    implementation(platform("androidx.compose:compose-bom:2026.12.00"))
    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlin:kotlin-test-junit:2.5.0")
    testImplementation("org.json:json:20261213")

    androidTestImplementation("androidx.test.ext:junit:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    androidTestImplementation(platform("androidx.compose:compose-bom:2026.12.00"))
    androidTestImplementation("androidx.compose.ui:ui-test-junit4")

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
    add("qaImplementation", "androidx.compose.ui:ui-test-manifest")
}
