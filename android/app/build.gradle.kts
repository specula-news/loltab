plugins {
	id("com.android.application")
}

// GitHub Actions numbers every build; that number becomes the version (1.0.<build>), so the
// in-app updater can tell which GitHub release is newer. Local builds are 1.0.0.
val buildNumber = System.getenv("GITHUB_RUN_NUMBER")?.toIntOrNull() ?: 0
val appVersionName = "1.0.$buildNumber"

android {
	namespace = "app.loltab.browser"
	compileSdk = 37

	defaultConfig {
		applicationId = "app.loltab.browser"
		minSdk = 24
		targetSdk = 36
		versionCode = 1000 + buildNumber
		versionName = appVersionName
	}

	signingConfigs {
		// A fixed key so every build (local or GitHub Actions) can update the installed app.
		create("loltab") {
			storeFile = file("loltab-release.jks")
			storePassword = "loltab"
			keyAlias = "loltab"
			keyPassword = "loltab"
		}
	}

	buildTypes {
		release {
			isMinifyEnabled = false
			isShrinkResources = false
			signingConfig = signingConfigs.getByName("loltab")
		}
		debug {
			signingConfig = signingConfigs.getByName("loltab")
		}
	}

	buildFeatures {
		buildConfig = true
	}

	lint {
		abortOnError = false
		checkReleaseBuilds = false
	}
}

// The malware list names every single file on GitHub it has ever seen (28 MB). Only its sites go into the app.
val malwareList = file("src/main/assets/filters/urlhaus.txt")
val trimLists = tasks.register("trimLists") {
	val list = malwareList
	doLast {
		if (list.length() > 1_000_000) {
			val keep = list.useLines { lines -> lines.filter { it.startsWith("!") || it.startsWith("#") || '/' !in it }.toList() }
			list.writeText(keep.joinToString("\n", postfix = "\n"))
		}
	}
}
tasks.configureEach { if (name == "preBuild") dependsOn(trimLists) }

// The unit tests also write assets/filters/engine.bin, the blocker ready to use (EngineFileTest): before the app is packed.
tasks.configureEach { if (name == "mergeReleaseAssets") dependsOn("testDebugUnitTest") }
tasks.withType<Test>().configureEach { outputs.upToDateWhen { false } }

base.archivesName.set("loltab-v$appVersionName")

dependencies {
	// Back button with Android's predictive back, file picker results.
	implementation("androidx.activity:activity:1.13.0")
	// Scripts that run before a page's own, page ↔ app messages, Loltab's own pages.
	implementation("androidx.webkit:webkit:1.12.1")
	// The QR code for getting your bookmarks from a phone or computer.
	implementation("com.google.zxing:core:3.5.3")
	testImplementation("junit:junit:4.13.2")
}
