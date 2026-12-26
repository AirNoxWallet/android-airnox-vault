import groovy.json.JsonSlurper
import org.jetbrains.kotlin.gradle.tasks.KotlinCompile

plugins {
    alias(libs.plugins.android.application)
    alias(libs.plugins.kotlin.android)
    alias(libs.plugins.kotlin.compose)
}

/** Packages the verified-token list as the asset the native library screens contracts against. */
abstract class CopyTokenList : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @TaskAction
    fun copy() {
        val file = source.get().asFile
        file.copyTo(outputDirectory.get().file(file.name).asFile, overwrite = true)
    }
}

/** Writes one Kotlin file of the package `app.airnox.vault.chain` from a JSON file in `data/`. */
abstract class GenerateTable : DefaultTask() {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: RegularFileProperty

    @get:OutputDirectory
    abstract val outputDirectory: DirectoryProperty

    @get:Internal
    protected abstract val fileName: String

    protected abstract fun declarations(json: Any): String

    @TaskAction
    fun generate() {
        val file = source.get().asFile
        val out = outputDirectory.get().file("app/airnox/vault/chain/$fileName").asFile
        out.parentFile.mkdirs()
        out.writeText(
            "// Generated from data/${file.name}. Do not edit.\npackage app.airnox.vault.chain\n\n" +
                declarations(JsonSlurper().parse(file, "UTF-8")),
        )
    }

    /** [text] as a Kotlin string literal that holds exactly [text], never a template. */
    protected fun literal(text: Any?): String =
        "\"" + text.toString().replace("\\", "\\\\").replace("\"", "\\\"").replace("$", "\\$")
            .replace("\t", "\\t").replace("\n", "\\n") + "\""

    @Suppress("UNCHECKED_CAST")
    protected fun families(json: Any): Map<String, List<Map<String, Any>>> = json as Map<String, List<Map<String, Any>>>
}

abstract class GenerateChainTickers : GenerateTable() {
    override val fileName get() = "PinnedChainTickers.kt"

    override fun declarations(json: Any): String {
        val chains = families(json).getValue("chains")
        val tickers = chains.joinToString("") { "    ${literal(it["key"])} to ${literal(it["ticker"])},\n" }
        val testnets = chains.filter { it["testnet"] == true }.joinToString("") { "    ${literal(it["key"])},\n" }
        return "internal val PINNED_CHAIN_TICKERS: Map<String, String> = mapOf(\n$tickers)\n\n" +
            "internal val PINNED_TEST_NETWORKS: Set<String> = setOf(\n$testnets)\n"
    }
}

abstract class GenerateTokenNames : GenerateTable() {
    override val fileName get() = "PinnedTokens.kt"

    override fun declarations(json: Any): String {
        val rows = families(json).filterKeys { it in TOKEN_FAMILIES }.flatMap { (family, tokens) ->
            tokens.map {
                "    TokenName(${literal("nt:$family:ci:${it["chain_id"]}")}, ${literal(it["contract"])}, " +
                    "${literal(it["symbol"])}, ${it["decimals"]}),\n"
            }
        }
        return "internal val PINNED_TOKENS: List<TokenName> = listOf(\n${rows.joinToString("")})\n"
    }

    private companion object {
        /** The network families with a token standard the app can name. */
        val TOKEN_FAMILIES = setOf("evm", "solana", "tron", "sui", "ton")
    }
}

/** One text constant, not a list: 2,600 rows in one initialiser would pass the JVM's 64 KB method limit. */
abstract class GenerateNetworkNames : GenerateTable() {
    override val fileName get() = "PinnedNetworkNames.kt"

    override fun declarations(json: Any): String {
        val table = families(json).entries.joinToString("") { (family, networks) ->
            networks.joinToString("") { "$family\t${it["chain_id"]}\t${it["name"]}\n" }
        }
        return "internal val PINNED_NETWORK_NAMES: String = ${literal(table)}\n"
    }
}

val data = rootProject.layout.projectDirectory.dir("data")

val copyTokenList = tasks.register<CopyTokenList>("copyTokenList") { source.set(data.file("tokens.json")) }
val generateChainTickers = tasks.register<GenerateChainTickers>("generateChainTickers") { source.set(data.file("chains.json")) }
val generateTokenNames = tasks.register<GenerateTokenNames>("generateTokenNames") { source.set(data.file("tokens.json")) }
val generateNetworkNames = tasks.register<GenerateNetworkNames>("generateNetworkNames") { source.set(data.file("networks.json")) }

androidComponents {
    onVariants { variant ->
        variant.sources.assets?.addGeneratedSourceDirectory(copyTokenList, CopyTokenList::outputDirectory)
        // The java source set: the Kotlin compiler reads it too, and it ignores one added to `sources.kotlin` here.
        variant.sources.java?.apply {
            addGeneratedSourceDirectory(generateChainTickers, GenerateChainTickers::outputDirectory)
            addGeneratedSourceDirectory(generateTokenNames, GenerateTokenNames::outputDirectory)
            addGeneratedSourceDirectory(generateNetworkNames, GenerateNetworkNames::outputDirectory)
        }
    }
}

tasks.withType<Test>().configureEach {
    // Tests read these files at run time, so a change to one has to run them again.
    inputs.files(fileTree("src/main")).withPropertyName("mainSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(data).withPropertyName("data").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("airnox.tokenDictionary", data.file("tokens.json").asFile.path)
    systemProperty("airnox.networkDictionary", data.file("networks.json").asFile.path)
}

android {
    namespace = "app.airnox.vault"
    compileSdk = 35

    defaultConfig {
        applicationId = "app.airnox.vault"
        minSdk = 28
        targetSdk = 35
        // major * 10000 + minor * 100 + patch of versionName
        versionCode = 905
        versionName = "0.9.5"
        vectorDrawables { useSupportLibrary = true }

        // Two APKs: arm64-v8a with x86_64 by default, the 32-bit one with -PvaultAbi=armeabi-v7a.
        ndk {
            val only = providers.gradleProperty("vaultAbi").orNull
            require(only == null || only == "armeabi-v7a") { "vaultAbi is armeabi-v7a or unset, not $only" }
            abiFilters += only?.let { listOf(it) } ?: listOf("arm64-v8a", "x86_64")
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(getDefaultProguardFile("proguard-android-optimize.txt"), "proguard-rules.pro")
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }
    kotlinOptions {
        jvmTarget = "17"
    }
    buildFeatures {
        compose = true
        buildConfig = true
        viewBinding = true
    }
    androidResources {
        generateLocaleConfig = true
    }
    // The prebuilt libraries are packaged byte for byte, with or without an NDK installed.
    packaging {
        jniLibs.keepDebugSymbols += "**/*.so"
    }
}

// Kotlin writes the module's name into the names of internal functions: one name, "vault", for every variant. The test
// compilations keep their own.
tasks.withType<KotlinCompile>().matching { "Test" !in it.name }.configureEach {
    compilerOptions.moduleName.set("vault")
}

dependencies {
    implementation(libs.androidx.core.ktx)
    implementation(libs.androidx.lifecycle.runtime.ktx)
    implementation(libs.androidx.lifecycle.runtime.compose)
    implementation(libs.androidx.activity.compose)

    implementation(platform(libs.androidx.compose.bom))
    implementation(libs.androidx.ui)
    implementation(libs.androidx.ui.graphics)
    implementation(libs.androidx.ui.tooling.preview)
    implementation(libs.androidx.material3)
    implementation(libs.androidx.datastore.preferences)
    implementation(libs.androidx.core.splashscreen)
    implementation(libs.androidx.biometric)
    implementation(libs.androidx.fragment.ktx)
    implementation(libs.androidx.appcompat)
    implementation(libs.material)

    implementation(libs.androidx.camera.core)
    implementation(libs.androidx.camera.camera2)
    implementation(libs.androidx.camera.lifecycle)
    implementation(libs.androidx.camera.view)

    // Humanized Hash: the picture of an address, drawn the same on the phone and in the desktop wallet.
    implementation(libs.hh)

    testImplementation(libs.junit)
}
