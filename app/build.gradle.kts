import com.android.build.api.artifact.SingleArtifact

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("org.jlleitschuh.gradle.ktlint")
}

android {
    namespace = "com.arjun.gander"
    compileSdk = 36
    // Pinned so a machine with only the current build tools installed builds
    // without AGP trying to download its default revision.
    buildToolsVersion = "36.0.0"

    defaultConfig {
        applicationId = "io.github.anson29liu.ganderoffice"
        minSdk = 26
        targetSdk = 36
        versionCode = 54
        versionName = "2.16-office.1"

        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        // A device test that hangs blocks the whole nightly run behind it, and
        // an emulator gives no sign of the difference between slow and stuck.
        // Three minutes is far longer than the slowest of these needs.
        testInstrumentationRunnerArguments["timeout_msec"] = "180000"
    }

    // The fork's release keystore is intentionally not in the repo, and neither is
    // any password for it: both live only with the maintainer, backed up outside
    // GitHub (losing them means no future build can update an installed copy).
    // Without keystore/gander-office.jks and GANDER_OFFICE_STORE_PASSWORD /
    // GANDER_OFFICE_KEY_PASSWORD in ~/.gradle/gradle.properties, the release build
    // is unsigned and debug builds still work. There is deliberately no fallback
    // password: a password committed to this public file is a password published,
    // and a throwaway one would silently sign a release nobody can update.
    val releaseKeystore = rootProject.file("keystore/gander-office.jks")
    val storePass = findProperty("GANDER_OFFICE_STORE_PASSWORD") as String?
    if (releaseKeystore.exists() && storePass != null) {
        val keyPass = (findProperty("GANDER_OFFICE_KEY_PASSWORD") as String?) ?: storePass
        signingConfigs {
            create("release") {
                storeFile = releaseKeystore
                storePassword = storePass
                keyAlias = "gander-office"
                keyPassword = keyPass
            }
        }
    }

    buildTypes {
        release {
            // Most of the dex is library code nothing here calls, which R8 drops, as
            // shrinkResources drops unused resources. Obfuscation buys no secrecy in an
            // open repo; the shrinking is the point. proguard-rules.pro says why line
            // numbers survive it.
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
            signingConfig = signingConfigs.findByName("release")
        }
        debug {
            // No applicationId suffix, unlike upstream: the fork's applicationId
            // already installs alongside upstream Gander, and a suffix would make
            // a debug APK report a different applicationId from the one this fork
            // publishes and updates. A debug build therefore cannot sit beside a
            // release build of Gander Office itself; that is the trade taken.
        }
    }

    // No per-ABI split: the app ships no native code, so one APK serves every
    // architecture.

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    kotlinOptions {
        jvmTarget = "17"
        // A new warning fails the commit that adds it. An incremental build prints only the files
        // it recompiles, so a warning left alone would otherwise scroll past once and be gone.
        allWarningsAsErrors = true
    }

    buildFeatures {
        // No AIDL: the isolated PDF renderer it served is not in this fork.
        aidl = false
    }

    // AGP signs an encrypted list of the dependencies into the APK, which only Google can read and
    // F-Droid flags. The bundle keeps its copy, which Play Console reads to warn about an SDK.
    dependenciesInfo {
        includeInApk = false
    }

    lint {
        // Warnings are frozen into the baseline below, so that a new one fails the
        // build while the existing ones stay visible in the report rather than
        // blocking every change until they are all fixed. Some are accessibility
        // warnings, which is the category Play's pre-launch report reads, and
        // frozen is not fixed: they are worth coming back to.
        //
        // The three "newer version available" checks are off because they cannot
        // be baselined. Lint matches a baseline entry by its exact message, and
        // theirs name whatever upstream published last, so a frozen one stops
        // matching the day a dependency releases and turns the build red with no
        // change here at all.
        //
        // OldTargetApi is off for a like reason: it fires once lint knows of an
        // Android newer than targetSdk, which AGP 8.13 and the API 37 SDK brought
        // with no change here. The target moves when Play requires it.
        //
        // Regenerate after fixing some: delete app/lint-baseline.xml, run
        // ./gradlew lintDebug (it fails once, on purpose, having written a new
        // baseline), and read the diff before committing it.
        disable += setOf(
            "GradleDependency", "AndroidGradlePluginVersion", "NewerVersionAvailable", "OldTargetApi"
        )
        baseline = file("lint-baseline.xml")
        warningsAsErrors = true
        // A lint failure should stop CI, not be buried in a report nobody opens
        abortOnError = true
    }

    testOptions {
        unitTests {
            // Robolectric reads the merged manifest, the resource table and the
            // assets directory. Without this it gets none of them, and every test
            // that inflates a layout or reads viewer/ fails on a missing resource.
            isIncludeAndroidResources = true
            // Some tests read files straight off the disk, where Gradle cannot see
            // them: ReleaseHygieneTest the changelog, the ProGuard rules, the store
            // listing and this file, VendoredLibsTest docs/VENDORED.md and the fetch
            // script, RangeParityTest the range cases. Declared as inputs, an edit to
            // any of them on its own reruns the tests instead of leaving them up to
            // date and unrun. The assets they read are inputs already.
            all { test ->
                test.inputs.files(
                    rootProject.file("CHANGELOG.md"),
                    file("proguard-rules.pro"),
                    rootProject.fileTree("fastlane/metadata/android") { include("**/*.txt") },
                    file("build.gradle.kts"),
                    rootProject.file("docs/VENDORED.md"),
                    rootProject.file("scripts/fetch-viewer-libs.sh"),
                    rootProject.file("tests/fixtures/range-cases.json"),
                ).withPropertyName("filesReadOffDisk")
                // Every test class shares one JVM, and Gradle gives it 512 MB unless told
                // otherwise; the Robolectric tests together want more than that.
                test.maxHeapSize = "1g"
            }
        }
    }

    // The fixture documents live outside the module because three different test
    // tiers read the same files: unit tests as resources, instrumented tests as
    // assets in the test APK, and the Python viewer tests straight off disk.
    // One directory, generated by tests/fixtures/make_fixtures.py.
    sourceSets {
        getByName("test") { resources.srcDir("../tests/fixtures/files") }
        // The instrumented tests read the same files, but out of the test
        // APK's assets, because a device has no access to the repo.
        getByName("androidTest") { assets.srcDir("../tests/fixtures/files") }
    }
}

// The promise is narrow and named: documents are read offline, and the only network
// use is the manual update check in About. Permissions also arrive transitively, and
// naming the two we mean in the manifest does not stop the next dependency bump adding
// a third that would surface in the install prompt rather than the build. So assert
// the invariant on the merged manifest instead of trusting the manifest alone.
//
// Exact names, not suffixes: INTERNET and REQUEST_INSTALL_PACKAGES are the whole
// allowance, each for the update module and nothing else. The dynamic-receiver
// permission androidx.core declares is signature level, self-granted and never shown
// to the user, so it is allowed by its suffix on the variant's applicationId.
val permissionAllowlist = setOf(
    // The manual update check: ask GitHub for the latest release, download its APK.
    "android.permission.INTERNET",
    // Handing that APK, once its SHA-256 verifies, to the system installer.
    "android.permission.REQUEST_INSTALL_PACKAGES",
)
val permissionAllowlistSuffixes = setOf(
    ".DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"
)

// The components other apps may start or send to, for the same reason: a dependency can export
// one without a word, as androidx.profileinstaller did.
val exportedAllowlist = setOf(
    // The launcher's icon
    "com.arjun.gander.MainActivity",
    // Open with and Share from other apps, which take only a content URI: see INTERNAL_VIEWER
    "com.arjun.gander.ViewerActivity",
    // Only a sender holding android.permission.DUMP, the shell's, can reach it
    "androidx.profileinstaller.ProfileInstallReceiver",
)

// The Kotlin style, as .editorconfig at the root sets it: ./gradlew ktlintCheck, or ktlintFormat
ktlint {
    version.set("1.8.0")
}

androidComponents.onVariants { variant ->
    val suffix = variant.name.replaceFirstChar { it.uppercase() }
    val mergedManifest = variant.artifacts.get(SingleArtifact.MERGED_MANIFEST)
    val appId = variant.applicationId

    val checkPermissions = tasks.register("check${suffix}Permissions") {
        description = "Fails if the merged manifest requests a permission or exports a component we did not sign off on."
        val manifestFile = mergedManifest
        val allowedSuffixes = permissionAllowlistSuffixes
        val allowedExact = permissionAllowlist
        val allowedExports = exportedAllowlist
        val applicationId = appId
        val stamp = layout.buildDirectory.file("reports/permissions/$suffix.txt")
        inputs.file(manifestFile)
        outputs.file(stamp)
        doLast {
            val android = "http://schemas.android.com/apk/res/android"
            val manifest = javax.xml.parsers.DocumentBuilderFactory.newInstance()
                .apply { isNamespaceAware = true }
                .newDocumentBuilder()
                .parse(manifestFile.get().asFile)
            fun elements(vararg tags: String) = tags.flatMap { tag ->
                val found = manifest.getElementsByTagName(tag)
                (0 until found.length).map { found.item(it) as org.w3c.dom.Element }
            }
            val requested = elements("uses-permission", "uses-permission-sdk-23")
                .map { it.getAttributeNS(android, "name") }
            val allowed = allowedExact + allowedSuffixes.map { applicationId.get() + it }.toSet()
            val unexpected = requested.filterNot { it in allowed }
            if (unexpected.isNotEmpty()) {
                throw GradleException(
                    buildString {
                        appendLine("Gander Office ships with only INTERNET and REQUEST_INSTALL_PACKAGES, but $suffix requests:")
                        unexpected.forEach { appendLine("    $it") }
                        appendLine()
                        appendLine("A dependency added these. Either strip each one with")
                        appendLine("tools:node=\"remove\" in AndroidManifest.xml, or add it to")
                        append("permissionAllowlist in app/build.gradle.kts with a reason.")
                    }
                )
            }
            val exported = elements("activity", "activity-alias", "service", "receiver", "provider")
                .filter { it.getAttributeNS(android, "exported") == "true" }
                .map { it.getAttributeNS(android, "name") }
            val unexpectedExports = exported.filterNot { it in allowedExports }
            if (unexpectedExports.isNotEmpty()) {
                throw GradleException(
                    buildString {
                        appendLine("$suffix exports components other apps can reach that nobody signed off on:")
                        unexpectedExports.forEach { appendLine("    $it") }
                        appendLine()
                        appendLine("A dependency added these. Either set android:exported=\"false\" on each")
                        appendLine("with tools:replace=\"android:exported\" in AndroidManifest.xml, or add it")
                        append("to exportedAllowlist in app/build.gradle.kts with a reason.")
                    }
                )
            }
            stamp.get().asFile.apply {
                parentFile.mkdirs()
                writeText((requested + exported).joinToString("\n"))
            }
        }
    }

    // Variant tasks are not registered yet while onVariants runs, so match lazily.
    //
    // Every output: assemble builds the APK that goes to GitHub releases, bundle the AAB that goes
    // to Play, which doesn't depend on assemble, and package the APK that install puts on a phone,
    // which doesn't either.
    tasks.matching { it.name == "assemble$suffix" || it.name == "bundle$suffix" || it.name == "package$suffix" }
        .configureEach { dependsOn(checkPermissions) }
}

dependencies {
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.8.0")
    implementation("com.google.android.material:material:1.14.0")
    implementation("androidx.recyclerview:recyclerview:1.4.0")
    implementation("androidx.webkit:webkit:1.18.0")

    testImplementation("junit:junit:4.13.2")
    testImplementation("com.google.truth:truth:1.4.5")
    // 4.16.1 is the first to support SDK 36, which is why the toolchain has to be JDK 21.
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core-ktx:1.7.0")
    testImplementation("androidx.test.ext:junit-ktx:1.3.0")

    androidTestImplementation("com.google.truth:truth:1.4.5")
    androidTestImplementation("androidx.test:core-ktx:1.7.0")
    androidTestImplementation("androidx.test:runner:1.7.0")
    androidTestImplementation("androidx.test.ext:junit-ktx:1.3.0")
    androidTestImplementation("androidx.test.espresso:espresso-core:3.7.0")
    // The WebView matchers: the only way to assert on what a viewer page drew
    androidTestImplementation("androidx.test.espresso:espresso-web:3.7.0")
    androidTestImplementation("androidx.test.espresso:espresso-intents:3.7.0")
    // Runs Google's accessibility checks on every Espresso action, which is
    // the same scan Play's pre-launch report applies to the native views
    androidTestImplementation("androidx.test.espresso:espresso-accessibility:3.7.0")
}
