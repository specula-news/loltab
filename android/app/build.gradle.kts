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

base.archivesName.set("loltab-v$appVersionName")

dependencies {
	// Back button with Android's predictive back, file picker results.
	implementation("androidx.activity:activity:1.13.0")
	// Scripts that run before a page's own, page ↔ app messages, Loltab's own pages.
	implementation("androidx.webkit:webkit:1.12.1")
	testImplementation("junit:junit:4.13.2")
}
