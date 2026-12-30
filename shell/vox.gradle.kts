// Vox (scouter_kit/examples/ssh) as part of this app: the same sources, built as a library.
// shell/prepare-vox.py has pointed its Termux code at this app before Gradle runs.
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import org.jetbrains.kotlin.gradle.dsl.KotlinVersion

plugins {
    id("com.android.library")
    id("org.jetbrains.kotlin.android")
}

val ssh = projectDir.parentFile // examples/ssh
val third = ssh.resolve("native/third_party")
val kit = ssh.resolve("../..")
val ready = ssh.resolve("native/ready") // the native part, compiled before (shell/get-vox.sh); without it Gradle compiles it
val app = ssh.resolve("app/build.gradle.kts").readText()
fun of(what: String) = Regex("$what = \"?([0-9.]+)").find(app)!!.groupValues[1]

android {
    namespace = "scouterkit.ssh"
    compileSdk = 34 // this and Kotlin's rules as in Vox's own build: that is what it was written and tested with
    ndkVersion = "27.3.13750724"

    defaultConfig {
        minSdk = 31
        buildConfigField("int", "VERSION_CODE", of("versionCode"))
        buildConfigField("String", "VERSION_NAME", "\"${of("versionName")}\"")
        buildConfigField("String", "FLAVOR", "\"glasses\"")
        ndk { abiFilters += "arm64-v8a" }
        externalNativeBuild {
            cmake {
                arguments += listOf("-DTHIRD_PARTY_DIR=$third/out", "-DANDROID_STL=c++_static",
                    "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON", "-DARMS=glasses", "-DVOX_LLM=ON",
                    "-DLLAMA_DIR=$third/llama/llama.cpp", "-DOPENCL_DIR=$third/opencl")
            }
        }
    }
    if (!ready.exists()) externalNativeBuild { cmake { path = ssh.resolve("native/CMakeLists.txt"); version = "3.31.6" } }
    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    buildFeatures { buildConfig = true }
    lint { checkReleaseBuilds = false; abortOnError = false }
    packaging { jniLibs.excludes += "**/libOpenCL.so" }
}
kotlin { compilerOptions { jvmTarget.set(JvmTarget.JVM_17); languageVersion.set(KotlinVersion.KOTLIN_2_1) } }

val copiedAssets = layout.buildDirectory.dir("generated/copied/assets")
val copiedRes = layout.buildDirectory.dir("generated/copied/res")
val copyAssets = tasks.register<Sync>("copyAssets") {
    from(ssh.resolve("NOTICE"))
    from(ssh.resolve("licenses")) { into("licenses") }
    from(kit.resolve("third_party/departure_mono_nerd/DepartureMonoNerdFontMono-Regular.otf")) { rename { "departure_mono_nerd.otf" } }
    from(kit.resolve("go/examples/term/fonts/departure_mono_nerd.skf"))
    into(copiedAssets)
}
val copyRes = tasks.register<Sync>("copyRes") {
    from(ssh.resolve("icon.png")) { into("drawable-nodpi") }
    into(copiedRes)
}
android.sourceSets.getByName("main") {
    assets.srcDir(copiedAssets)
    res.srcDir(copiedRes)
    java.srcDir(kit.resolve("third_party/sherpa_onnx_kotlin"))
    jniLibs.srcDir(if (ready.exists()) ready else third.resolve("sherpa/jniLibs"))
}
tasks.named("preBuild") { dependsOn(copyAssets, copyRes) }

dependencies {
    implementation("com.github.mwiede:jsch:2.28.8")
    implementation("org.bouncycastle:bcprov-jdk18on:1.86")
}
