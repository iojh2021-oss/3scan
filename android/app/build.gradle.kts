plugins { id("com.android.application"); id("org.jetbrains.kotlin.android") }

// کپی index.html ریشه‌ی مخزن به assets هنگام build
val webDir = layout.buildDirectory.dir("generated/web")
val copyWeb by tasks.registering(Copy::class) {
    from(rootProject.projectDir.parentFile.resolve("index.html"))
    into(webDir)
}

android {
    namespace = "ir.unicode.learn"
    compileSdk = 34
    defaultConfig { applicationId = "ir.unicode.learn"; minSdk = 24; targetSdk = 34; versionCode = 1; versionName = "1.0" }
    compileOptions { sourceCompatibility = JavaVersion.VERSION_17; targetCompatibility = JavaVersion.VERSION_17 }
    kotlinOptions { jvmTarget = "17" }
    sourceSets["main"].assets.srcDir(webDir)
}
tasks.matching { it.name.startsWith("merge") && it.name.endsWith("Assets") }.configureEach { dependsOn(copyWeb) }
