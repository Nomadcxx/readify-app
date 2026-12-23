import java.util.Properties
import javax.inject.Inject
import org.gradle.process.ExecOperations

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.kotlin.compose)
    alias(libs.plugins.ksp)
}

/** Builds the shared TypeScript reader page into this app's assets. */
abstract class BuildReader @Inject constructor(private val exec: ExecOperations) : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val sources: ConfigurableFileCollection

    @get:Internal
    abstract val repository: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun build() {
        exec.exec {
            workingDir(repository)
            commandLine("pnpm", "build:android-reader", "--outDir", output.get().asFile.path)
        }
    }
}

val repositoryRoot = rootProject.layout.projectDirectory.dir("..")

val installReaderDependencies = tasks.register<Exec>("installReaderDependencies") {
    inputs.files(
        repositoryRoot.file("package.json"),
        repositoryRoot.file("pnpm-lock.yaml"),
        repositoryRoot.file("pnpm-workspace.yaml"),
    )
    outputs.file(repositoryRoot.file("node_modules/.modules.yaml"))
    workingDir(repositoryRoot)
    commandLine("pnpm", "install", "--frozen-lockfile")
}

val buildReader = tasks.register<BuildReader>("buildReader") {
    dependsOn(installReaderDependencies)
    repository = repositoryRoot
    sources.from(
        repositoryRoot.dir("src"),
        repositoryRoot.file("package.json"),
        repositoryRoot.file("pnpm-lock.yaml"),
        repositoryRoot.file("tsconfig.json"),
        repositoryRoot.file("vite.android.config.ts"),
    )
    // The same folder `pnpm build:android-reader` uses by itself.
    output = layout.buildDirectory.dir("generated/reader")
}

/** A file outside the repository with storeFile, storePassword and keyAlias. Without it, release builds are unsigned. */
val signing = providers.environmentVariable("READIFY_SIGNING").orNull?.let { path ->
    Properties().apply { load(providers.fileContents(layout.projectDirectory.file(path)).asText.get().reader()) }
}

android {
    namespace = "io.github.nomadcxx.readify"
    compileSdk {
        // Compose needs at least 37.1.
        version = release(37) { minorApiLevel = 1 }
    }
    buildToolsVersion = "37.0.0"

    defaultConfig {
        applicationId = "io.github.nomadcxx.readify"
        minSdk = 29
        targetSdk = 37
        versionCode = 1
        versionName = "0.1.0"
        testInstrumentationRunner = "androidx.test.runner.AndroidJUnitRunner"
        manifestPlaceholders["label"] = "Readify"
    }

    signingConfigs {
        if (signing != null) {
            create("release") {
                storeFile = file(signing.getProperty("storeFile"))
                storePassword = signing.getProperty("storePassword")
                keyAlias = signing.getProperty("keyAlias")
                keyPassword = signing.getProperty("storePassword")
            }
        }
    }

    buildTypes {
        release {
            signingConfig = signingConfigs.findByName("release")
        }
        // Tests on a phone uninstall what they tested, so they get an app of their own.
        create("device") {
            initWith(getByName("debug"))
            applicationIdSuffix = ".tests"
            manifestPlaceholders["label"] = "Readify tests"
            matchingFallbacks += "debug"
        }
    }
    testBuildType = "device"

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
}

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(buildReader, BuildReader::output)
    }
}

dependencies {
    implementation(platform(libs.compose.bom))
    implementation(libs.activity.compose)
    implementation(libs.compose.material3)
    implementation(libs.coroutines.android)
    implementation(libs.coroutines.core)
    implementation(libs.media3.exoplayer)
    implementation(libs.media3.session)
    implementation(libs.okhttp)
    implementation(libs.room.runtime)
    implementation(libs.serialization.json)
    implementation(libs.webkit)
    ksp(libs.room.compiler)

    testImplementation(libs.coroutines.test)
    testImplementation(libs.junit)
    testImplementation(libs.media3.test.utils)
    testImplementation(libs.okhttp.mockwebserver)
    testImplementation(libs.robolectric)

    "deviceImplementation"(libs.compose.ui.test.manifest)

    androidTestImplementation(platform(libs.compose.bom))
    androidTestImplementation(libs.compose.ui.test.junit4)
    androidTestImplementation(libs.androidx.test.junit)
    androidTestImplementation(libs.androidx.test.runner)
}
