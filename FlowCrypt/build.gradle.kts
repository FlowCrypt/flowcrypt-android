/*
 * © 2016-present FlowCrypt a.s. Limitations apply. Contact human@flowcrypt.com
 * Contributors: denbond7
 */


import com.android.build.api.artifact.SingleArtifact
import com.android.build.api.dsl.ApplicationBuildType
import com.android.build.api.variant.ResValue
import com.android.ddmlib.DdmPreferences
import java.io.FileInputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Properties

//Setting global timeout for apk installation to 10 minutes. We need it for CI
DdmPreferences.setTimeOut(10 * 60 * 1000)

plugins {
  id("com.android.application")
  id("androidx.navigation.safeargs.kotlin")
  id("com.starter.easylauncher")
  id("kotlin-parcelize")
  id("com.google.devtools.ksp")
}

val gitCommitId = providers.exec {
  workingDir(rootProject.rootDir)
  commandLine("git", "rev-parse", "HEAD")
}.standardOutput.asText.map { it.trim().take(7) }

val gitBranchName = providers.exec {
  workingDir(rootProject.rootDir)
  commandLine("git", "rev-parse", "--abbrev-ref", "HEAD")
}.standardOutput.asText.map { it.trim() }

val keystoreProperties = Properties()
val propertiesFile = project.file("keystore.properties")
if (propertiesFile.exists()) {
  keystoreProperties.load(FileInputStream(propertiesFile))
}

kotlin {
  jvmToolchain(21)

  compilerOptions {
    jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_21)
    freeCompilerArgs.add("-opt-in=kotlin.RequiresOptIn")
  }
}

android {
  compileSdk = rootProject.extra["compileSdkVersion"] as Int
  buildToolsVersion = rootProject.extra["buildToolsVersion"] as String
  namespace = "com.flowcrypt.email"

  defaultConfig {
    /*
     The following argument makes the Android Test Orchestrator run its
     "pm clear" command after each test invocation. This command ensures
     that the app"s state is completely cleared between tests.
     */
    testInstrumentationRunnerArguments += mapOf("clearPackageData" to "true")

    applicationId = "com.flowcrypt.email"
    minSdk = rootProject.extra["minSdkVersion"] as Int
    targetSdk = rootProject.extra["targetSdkVersion"] as Int
    versionCode = rootProject.extra["appVersionCode"] as Int
    versionName = rootProject.extra["appVersionName"] as String
    testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
    buildConfigField("int", "MIN_SDK_VERSION", "$minSdk")
  }

  signingConfigs {
    create("release") {
      var keyStoreFile = keystoreProperties["storeFile"]?.toString()
      var keyStorePass = keystoreProperties["storePassword"]?.toString()
      var keySignAlias = keystoreProperties["keyAlias"]?.toString()
      var keyPass = keystoreProperties["keyPassword"]?.toString()

      if (project.hasProperty("runtimeSign")) {
        if (project.hasProperty("storeFile")) {
          keyStoreFile = project.property("storeFile") as? String
        }

        if (project.hasProperty("storePassword")) {
          keyStorePass = project.property("storePassword") as? String
        }

        if (project.hasProperty("keyAlias")) {
          keySignAlias = project.property("keyAlias") as? String
        }

        if (project.hasProperty("keyPassword")) {
          keyPass = project.property("keyPassword") as? String
        }
      }
      storeFile = file(keyStoreFile ?: "Store file is not defined")
      storePassword = keyStorePass
      keyAlias = keySignAlias
      keyPassword = keyPass
    }

    getByName("debug") {
      storeFile = file("debug.keystore")
      storePassword = "android"
      keyAlias = "flowcryptdebugkey"
      keyPassword = "android"
    }
  }

  buildTypes {
    getByName("release") {
      isMinifyEnabled = false
      proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
      signingConfig = signingConfigs.getByName("release")
    }

    // Shared by debug and uiTests. uiTests doesn't use initWith(debug) because overriding
    // inherited resValues triggers the AGP RES_VALUE_REPLACED warning.
    fun ApplicationBuildType.configureDebuggable(isHttpLogEnabled: Boolean) {
      isDebuggable = true
      isCrunchPngs = false
      applicationIdSuffix = ".debug"
      signingConfig = signingConfigs.getByName("debug")

      val httpLogLevel = if (isHttpLogEnabled) "BODY" else "NONE"
      buildConfigField("boolean", "IS_ACRA_ENABLED", "false")
      buildConfigField("boolean", "IS_HTTP_LOG_ENABLED", isHttpLogEnabled.toString())
      buildConfigField("String", "HTTP_LOG_LEVEL", "\"$httpLogLevel\"")
      resValue("string", "gradle_is_acra_enabled", "false")
      resValue("string", "gradle_is_http_log_enabled", isHttpLogEnabled.toString())
      resValue("string", "gradle_http_log_level", httpLogLevel)
    }

    getByName("debug") {
      configureDebuggable(isHttpLogEnabled = true)
      versionNameSuffix = "_" +
          defaultConfig.versionCode +
          "__" + SimpleDateFormat("yyyy_MM_dd").format(Date()) +
          "__" + gitCommitId.get()
    }

    create("uiTests") {
      configureDebuggable(isHttpLogEnabled = false)
      versionNameSuffix =
        "_test_" + defaultConfig.versionCode + "__" + SimpleDateFormat("yyyy_MM_dd").format(Date())
      buildConfigField("String", "ATTESTER_URL", "\"https://flowcrypt.test/attester/\"")
      buildConfigField(
        "String",
        "SHARED_TENANT_FES_URL",
        "\"https://flowcrypt.test/shared-tenant-fes/\""
      )
    }
  }

  testBuildType = "uiTests"

  sourceSets {
    getByName("androidTest").assets.directories.add("$projectDir/schemas")
  }

  flavorDimensions += "standard"

  productFlavors {
    //This is a consumer flavor. It's a base flavor
    create("consumer") {
      dimension = "standard"

      buildConfigField("boolean", "IS_ACRA_ENABLED", "true")
      buildConfigField("boolean", "IS_MAIL_DEBUG_ENABLED", "false")
      buildConfigField("boolean", "IS_HTTP_LOG_ENABLED", "false")
      buildConfigField("String", "HTTP_LOG_LEVEL", "\"NONE\"")
      buildConfigField("String", "ATTESTER_URL", "\"https://flowcrypt.com/attester/\"")
      buildConfigField(
        "String",
        "SHARED_TENANT_FES_URL",
        "\"https://flowcrypt.com/shared-tenant-fes/\""
      )
      resValue("string", "gradle_is_acra_enabled", "true")
      resValue("string", "gradle_is_mail_debug_enabled", "false")
      resValue("string", "gradle_is_http_log_enabled", "false")
      resValue("string", "gradle_http_log_level", "NONE")
    }

    //This is an enterprise flavor
    create("enterprise") {
      initWith(getByName("consumer"))
      dimension = "standard"
      applicationIdSuffix = ".enterprise"

      //https://github.com/FlowCrypt/flowcrypt-android/issues/2174
      buildConfigField("boolean", "IS_ACRA_ENABLED", "false")
      resValue("string", "gradle_is_acra_enabled", "false")
    }

    //This flavor must be used only for a development.
    //It has settings for a fast building (some features are disabled or not included).
    create("dev") {
      initWith(getByName("consumer"))
      dimension = "standard"
      versionNameSuffix = "_dev"
      buildConfigField("boolean", "IS_MAIL_DEBUG_ENABLED", "true")
      resValue("string", "gradle_is_mail_debug_enabled", "true")
    }
  }

  compileOptions {
    isCoreLibraryDesugaringEnabled = true
    sourceCompatibility = JavaVersion.VERSION_21
    targetCompatibility = JavaVersion.VERSION_21
  }

  buildFeatures {
    buildConfig = true
    viewBinding = true
    resValues = true
  }

  packaging {
    resources.excludes += setOf(
      "META-INF/DEPENDENCIES",
      "META-INF/LICENSE.md",
      "META-INF/NOTICE.md",
      "META-INF/INDEX.LIST",
      "META-INF/*.SF",
      "META-INF/*.DSA",
      "META-INF/*.RSA",
      "META-INF/javamail.providers",
      "META-INF/versions/9/OSGI-INF/MANIFEST.MF",
    )

    resources.pickFirsts += "META-INF/jakarta.providers"
  }

  lint {
    warningsAsErrors = true
    //we have to disable lint for 'GradleDependency' and 'AndroidGradlePluginVersion' checks as we
    //use dependabot for dependencies, Gradle and AGP. Otherwise, with warningsAsErrors, lint fails
    //on every branch as soon as a new Gradle or AGP version is released
    disable += listOf("GradleDependency", "AndroidGradlePluginVersion")
  }

  testOptions {
    animationsDisabled = true
    execution = "ANDROIDX_TEST_ORCHESTRATOR"

    //all local emulators share the same AVD name, so parallel shards need separate output dirs.
    //Otherwise every shard overwrites the same TEST-<device>.xml
    (project.findProperty("connectedTestsOutputDir") as String?)?.let { outputDir ->
      resultsDir = "$outputDir/results"
      reportDir = "$outputDir/reports"
    }

    unitTests.all {
      //Robolectric keeps a sandbox per SDK in one test JVM, and tests with
      //@Config(minSdk = ...) run on every SDK from minSdk up. The Gradle default (512m)
      //is not enough since Robolectric 4.18.
      it.maxHeapSize = "2g"
      it.jvmArgs(
        "--add-opens=java.base/java.lang=ALL-UNNAMED",
        "--add-opens=java.base/java.util=ALL-UNNAMED",
        "--add-opens=java.base/java.io=ALL-UNNAMED",
        "--add-opens=java.base/java.net=ALL-UNNAMED",
        "--add-opens=java.base/java.security=ALL-UNNAMED",
        "--add-opens=java.base/java.text=ALL-UNNAMED",
        "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
        "--add-opens=java.desktop/java.awt.font=ALL-UNNAMED"
      )

      it.testLogging {
        events = setOf(
          org.gradle.api.tasks.testing.logging.TestLogEvent.FAILED,
          org.gradle.api.tasks.testing.logging.TestLogEvent.PASSED,
          org.gradle.api.tasks.testing.logging.TestLogEvent.SKIPPED,
          org.gradle.api.tasks.testing.logging.TestLogEvent.STANDARD_ERROR
        )
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
        showStandardStreams = true
        showCauses = true
        showExceptions = true
        showStackTraces = true
      }

      it.addTestListener(object : TestListener {
        override fun beforeSuite(suite: TestDescriptor) {}
        override fun beforeTest(testDescriptor: TestDescriptor) {}
        override fun afterTest(testDescriptor: TestDescriptor, result: TestResult) {

        }

        override fun afterSuite(suite: TestDescriptor, result: TestResult) {
          if (suite.parent == null) {
            logger.lifecycle("----")
            logger.lifecycle("Test result: ${result.resultType}")
            logger.lifecycle(
              "Test summary: ${result.testCount} tests, " +
                  "${result.successfulTestCount} succeeded, " +
                  "${result.failedTestCount} failed, " +
                  "${result.skippedTestCount} skipped"
            )
          }
        }
      })
    }
  }
}

ksp {
  //used by Room, to test migrations
  arg("room.schemaLocation", "$projectDir/schemas")
}

// The per-variant release tasks are registered in onVariants below. Their
// providers are collected here so the aggregate tasks used by
// script/prod-release.sh (checkReleaseBuildsSize, renameReleaseBuilds) can
// depend on all of them.
val releaseApkSizeCheckTasks = mutableListOf<TaskProvider<Task>>()
val releaseBuildRenameTasks = mutableListOf<TaskProvider<Task>>()

androidComponents {

  beforeVariants { variantBuilder ->
    if (variantBuilder.name in setOf("devRelease", "devUiTests")) {
      println("INFO: Excluded \"${variantBuilder.name}\" from build variant list as unused")
      variantBuilder.enable = false
    }
  }

  // --- Applies to ALL variants ---
  onVariants { variant ->
    // Share applicationId as a res value
    variant.resValues.put(
      variant.makeResValueKey("string", "application_id"),
      ResValue(variant.applicationId.get())
    )
  }

  val releaseSelector = selector().withBuildType("release")

  // --- Release-only tasks ---
  onVariants(releaseSelector) { variant ->
    val cap = variant.name.replaceFirstChar { it.uppercase() }

    // APK output directory provider
    val apkDirProvider = variant.artifacts.get(SingleArtifact.APK)

    fun listApks(): List<File> {
      val dir = apkDirProvider.get().asFile
      return dir.walkTopDown().filter { it.isFile && it.extension == "apk" }.toList()
    }

    releaseApkSizeCheckTasks += tasks.register("check${cap}ApkSize") {
      description = "Fails if a release APK exceeds the maximum expected size"
      doLast {
        val apks = listApks()
        if (apks.isEmpty()) {
          throw GradleException("No APK files found in: ${apkDirProvider.get().asFile.absolutePath}")
        }

        val maxExpected = 50L * 1024L * 1024L
        apks.forEach { apk ->
          val size = apk.length()
          if (size > maxExpected) {
            throw GradleException(
              "Release APK is bigger than expected. max=$maxExpected, actual=$size, file=${apk.name}"
            )
          }
        }
      }
    }

    releaseBuildRenameTasks += tasks.register("rename${cap}Builds") {
      description = "Renames release APKs with version code, version name, and timestamp"
      doLast {
        val apks = listApks()
        if (apks.isEmpty()) {
          logger.lifecycle("No APK files found to rename in: ${apkDirProvider.get().asFile.absolutePath}")
          return@doLast
        }

        val ts = SimpleDateFormat("yyyy_MM_dd_HH_mm").format(Date())

        // If multiple outputs exist (splits), versionCode/versionName can differ;
        // fallback to defaultConfig if not available.
        val vCode =
          variant.outputs.singleOrNull()?.versionCode?.orNull ?: android.defaultConfig.versionCode
        val vName =
          variant.outputs.singleOrNull()?.versionName?.orNull ?: android.defaultConfig.versionName

        apks.forEach { apk ->
          val newName = apk.name.removeSuffix(".apk") + "_${vCode}_${vName}_${ts}.apk"
          val target = apk.parentFile.resolve(newName)

          if (!apk.renameTo(target)) {
            throw GradleException("Failed to rename ${apk.absolutePath} -> ${target.absolutePath}")
          } else {
            logger.lifecycle("Renamed: ${apk.name} -> ${target.name}")
          }
        }
      }
    }
  }
}


easylauncher {
  buildTypes {
    register("debug") {
      filters(
        chromeLike(
          ribbonColor = "#6600CC",
          labelColor = "#FFFFFF",
          gravity = com.project.starter.easylauncher.filter.ChromeLikeFilter.Gravity.BOTTOM,
          overlayHeight = 0.25f,
          textSizeRatio = 0.2f,
        )
      )
    }

    register("uiTests") {
      filters(
        chromeLike(
          label = "test",
          ribbonColor = "#E91E63",
          labelColor = "#FFFFFF",
          gravity = com.project.starter.easylauncher.filter.ChromeLikeFilter.Gravity.BOTTOM,
          overlayHeight = 0.25f,
          textSizeRatio = 0.2f,
        )
      )
    }
  }

  variants {
    register("devDebug") {
      filters(
        chromeLike(
          label = "dev",
          ribbonColor = "#CC5F00",
          labelColor = "#FFFFFF",
          gravity = com.project.starter.easylauncher.filter.ChromeLikeFilter.Gravity.BOTTOM,
          overlayHeight = 0.25f,
          textSizeRatio = 0.2f,
        )
      )
    }
  }
}

tasks.withType<Test>().configureEach {
  maxHeapSize = "1024m"
}

tasks.register("checkCorrectBranch") {
  description = "Fails if the current git branch is not master"
  val branchName = gitBranchName
  doLast {
    if (branchName.get() != "master") {
      throw GradleException("Please use 'master' branch to generate a release build")
    }
  }
}

tasks.register("checkReleaseBuildsSize") {
  description = "Fails if any release APK exceeds the maximum expected size"
  dependsOn(releaseApkSizeCheckTasks)
}

tasks.register("renameReleaseBuilds") {
  description = "Renames all release APKs with version code, version name, and timestamp"
  dependsOn(releaseBuildRenameTasks)
}

tasks.register<Copy>("copyReleaseApks") {
  description = "Copies release APKs from the build directory to the root release folder"
  includeEmptyDirs = false

  into(
    File(rootProject.rootDir, "release").apply {
      if (!exists() && !mkdirs()) {
        error("Can't create $name")
      }
    }
  )

  with(
    copySpec {
      from(layout.buildDirectory)
      include("**/*release*.apk")
    }
  )

  eachFile {
    //replace path to copy only apk file to the destination folder(without subdirectories)
    path = file.name
  }
}

val devDebugImplementation: Configuration = configurations.create("devDebugImplementation")
val uiTestsImplementation = configurations.named("uiTestsImplementation")

dependencies {
  ksp("com.github.bumptech.glide:ksp:5.0.10")
  ksp("androidx.annotation:annotation:1.11.0")
  ksp("androidx.room:room-compiler:2.8.5")
  //ACRA needs the following dependency to use a custom report sender

  ksp("dev.zacsweers.autoservice:auto-service-ksp:1.2.0")
  ksp("com.google.auto.service:auto-service:1.1.1")

  coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.5")

  devDebugImplementation("com.squareup.leakcanary:leakcanary-android:2.14")
  //uiTests is the build type for testing.
  //noinspection FragmentGradleConfiguration
  uiTestsImplementation("androidx.fragment:fragment-testing:1.9.2")
  uiTestsImplementation("androidx.test:core-ktx:1.7.0")

  androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
  androidTestImplementation("androidx.test.espresso:espresso-contrib:3.7.0")
  androidTestImplementation("androidx.test.espresso:espresso-intents:3.7.0")
  androidTestImplementation("androidx.test.espresso:espresso-web:3.7.0")
  androidTestImplementation("androidx.test.ext:junit:1.3.0")
  androidTestImplementation("androidx.test:runner:1.7.0")
  androidTestImplementation("androidx.test:rules:1.7.0")
  androidTestImplementation("androidx.test.ext:junit-ktx:1.3.0")
  androidTestImplementation("androidx.test.uiautomator:uiautomator:2.4.1")
  // room-testing, work-testing, and mockwebserver are also declared in testImplementation
  // below. That is not redundant: since AGP 9, androidTestImplementation no longer
  // inherits from testImplementation, so both declarations are required. Removing one
  // of the pairs breaks compilation of the other test source set. The IDE's
  // "declared multiple times" warning on these lines is a false positive.
  androidTestImplementation("androidx.room:room-testing:2.8.5")
  androidTestImplementation("androidx.arch.core:core-testing:2.2.0")
  androidTestImplementation("androidx.work:work-testing:2.12.0")
  androidTestImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
  androidTestImplementation("com.squareup.okhttp3:okhttp-tls:5.5.1")
  androidTestImplementation("com.athaydes.rawhttp:rawhttp-core:2.6.0")
  androidTestUtil("androidx.test:orchestrator:1.6.1")

  testImplementation("com.squareup.okhttp3:mockwebserver:5.5.1")
  testImplementation("com.flextrade.jfixture:jfixture:2.7.2")
  testImplementation("com.shazam:shazamcrest:0.11")
  testImplementation("org.robolectric:robolectric:4.18.1")
  //we need it to test Parcelable implementation
  testImplementation("org.jetbrains.kotlin:kotlin-reflect:2.5.0")
  testImplementation("junit:junit:4.13.2")
  testImplementation("androidx.room:room-testing:2.8.5")
  testImplementation("androidx.work:work-testing:2.12.0")
  testImplementation("io.github.classgraph:classgraph:5.0.4")

  implementation(fileTree(mapOf("dir" to "libs", "include" to listOf("*.jar"))))

  implementation("androidx.legacy:legacy-support-v4:1.0.0")
  implementation("androidx.appcompat:appcompat:1.8.0")
  implementation("androidx.legacy:legacy-preference-v14:1.0.0")
  implementation("androidx.cardview:cardview:1.0.0")
  implementation("androidx.browser:browser:1.10.0")
  implementation("androidx.recyclerview:recyclerview:1.4.0")
  implementation("androidx.recyclerview:recyclerview-selection:1.2.0")
  implementation("androidx.constraintlayout:constraintlayout:2.2.2")
  implementation("androidx.test.espresso:espresso-idling-resource:3.7.0")
  implementation("androidx.lifecycle:lifecycle-extensions:2.2.0")
  implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.0")
  implementation("androidx.lifecycle:lifecycle-livedata-ktx:2.11.0")
  implementation("androidx.lifecycle:lifecycle-process:2.11.0")
  implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.0")
  implementation("androidx.lifecycle:lifecycle-service:2.11.0")
  implementation("androidx.room:room-runtime:2.8.5")
  implementation("androidx.room:room-ktx:2.8.5")
  //we disabled warnings about paging-runtime-ktx because a newer version doesn't fit our needs
  //noinspection GradleDependency
  implementation("androidx.paging:paging-runtime-ktx:2.1.2")
  implementation("androidx.preference:preference-ktx:1.2.1")
  implementation("androidx.core:core-ktx:1.20.0")
  implementation("androidx.core:core-splashscreen:1.2.0")
  implementation("androidx.activity:activity-ktx:1.13.0")
  implementation("androidx.fragment:fragment-ktx:1.9.2")
  implementation("androidx.work:work-runtime-ktx:2.12.0")
  implementation("androidx.navigation:navigation-fragment-ktx:2.10.2")
  implementation("androidx.navigation:navigation-ui-ktx:2.10.2")
  implementation("androidx.navigation:navigation-runtime-ktx:2.10.2")
  implementation("androidx.webkit:webkit:1.18.0")
  implementation("androidx.credentials:credentials:1.6.0")
  implementation("androidx.credentials:credentials-play-services-auth:1.6.0")

  implementation("com.google.android.gms:play-services-base:18.11.1")
  implementation("com.google.android.gms:play-services-auth:22.0.0")
  implementation("com.google.android.material:material:1.14.0")
  implementation("com.google.android.flexbox:flexbox:3.0.0")
  implementation("com.google.android.libraries.identity.googleid:googleid:1.2.1")

  implementation("com.google.code.gson:gson:2.15.0")
  implementation("com.google.api-client:google-api-client-android:2.9.4")
  implementation("com.google.apis:google-api-services-gmail:v1-rev20251201-2.0.0")
  //ACRA needs the following dependency to use a custom report sender
  implementation("com.google.auto.service:auto-service-annotations:1.1.1")

  implementation("com.squareup.retrofit2:retrofit:3.0.0")
  implementation("com.squareup.retrofit2:converter-gson:3.0.0")
  implementation("com.squareup.retrofit2:converter-scalars:3.0.0")
  implementation("com.squareup.okio:okio:3.19.0")
  implementation("com.squareup.okhttp3:logging-interceptor:5.5.1")

  implementation("com.github.bumptech.glide:glide:5.0.10")
  implementation("com.nulab-inc:zxcvbn:1.9.0")
  implementation("com.burhanrashid52:photoeditor:3.1.1")
  implementation("com.googlecode.owasp-java-html-sanitizer:owasp-java-html-sanitizer:20261223.1")
  implementation("com.sandinh:zbase32-commons-codec_2.12:1.0.0")
  implementation("org.bitbucket.b_c:jose4j:0.9.7")
  implementation("org.jsoup:jsoup:1.24.1")
  implementation("org.jetbrains.kotlinx:kotlinx-coroutines-core:1.11.0")
  //kotlinx-serialization-core added to fix runtime issue with dependencies conflict.
  //Maybe it will be removed in future.
  implementation("org.jetbrains.kotlinx:kotlinx-serialization-core:1.13.0")
  implementation("org.pgpainless:pgpainless-core:2.0.5")
  implementation("org.eclipse.angus:angus-mail:2.0.5")
  implementation("org.eclipse.angus:gimap:2.0.5")
  implementation("commons-io:commons-io:2.22.0")
  implementation("net.openid:appauth:0.11.1")
  implementation("ch.acra:acra-http:5.14.2")
  implementation("io.github.everythingme:overscroll-decor-android:1.1.1")

  constraints {
    //due to https://github.com/FlowCrypt/flowcrypt-security/issues/199
    implementation("commons-codec:commons-codec:1.23.0") {
      because("version 1.11 has VULNERABILITY DESCRIPTION CWE-200")
    }
  }
}
