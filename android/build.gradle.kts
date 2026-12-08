// Same toolchain as Lolish's Project (Android Gradle Plugin 9 with its built-in Kotlin).
plugins {
	id("com.android.application") version "9.5.1" apply false
}

buildscript {
	dependencies {
		// AGP 9 uses built-in Kotlin; this pins the Kotlin compiler version.
		classpath("org.jetbrains.kotlin:kotlin-gradle-plugin:2.4.21")
	}
}
