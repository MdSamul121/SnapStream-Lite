import com.android.build.api.instrumentation.AsmClassVisitorFactory
import com.android.build.api.instrumentation.ClassContext
import com.android.build.api.instrumentation.ClassData
import com.android.build.api.instrumentation.InstrumentationParameters
import com.android.build.api.instrumentation.InstrumentationScope
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.android")
    id("com.google.devtools.ksp")
}

abstract class UrlCodecBackportFactory : AsmClassVisitorFactory<InstrumentationParameters.None> {
    override fun createClassVisitor(
        classContext: ClassContext,
        nextClassVisitor: ClassVisitor
    ): ClassVisitor {
        return object : ClassVisitor(Opcodes.ASM9, nextClassVisitor) {
            override fun visitMethod(
                access: Int,
                name: String?,
                descriptor: String?,
                signature: String?,
                exceptions: Array<out String>?
            ): MethodVisitor {
                val mv = super.visitMethod(access, name, descriptor, signature, exceptions)
                return object : MethodVisitor(Opcodes.ASM9, mv) {
                    override fun visitMethodInsn(
                        opcode: Int,
                        owner: String?,
                        mName: String?,
                        mDesc: String?,
                        isInterface: Boolean
                    ) {
                        if (opcode == Opcodes.INVOKESTATIC &&
                            mDesc == "(Ljava/lang/String;Ljava/nio/charset/Charset;)Ljava/lang/String;"
                        ) {
                            if (owner == "java/net/URLDecoder" && mName == "decode") {
                                super.visitMethodInsn(
                                    Opcodes.INVOKESTATIC,
                                    "com/snapstream/lite/util/CompatUrlCodec",
                                    "decode",
                                    mDesc,
                                    false
                                )
                                return
                            }
                            if (owner == "java/net/URLEncoder" && mName == "encode") {
                                super.visitMethodInsn(
                                    Opcodes.INVOKESTATIC,
                                    "com/snapstream/lite/util/CompatUrlCodec",
                                    "encode",
                                    mDesc,
                                    false
                                )
                                return
                            }
                        }
                        super.visitMethodInsn(opcode, owner, mName, mDesc, isInterface)
                    }
                }
            }
        }
    }

    override fun isInstrumentable(classData: ClassData): Boolean {
        return classData.className.startsWith("org.schabi.newpipe.")
    }
}

android {
    namespace = "com.snapstream.lite"
    compileSdk = 35

    defaultConfig {
        applicationId = "com.snapstream.lite"
        minSdk = 21
        targetSdk = 35
        versionCode = 14
        versionName = "1.0.13"
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            signingConfig = signingConfigs.getByName("debug")
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        debug {
            isMinifyEnabled = false
        }
    }

    splits {
        abi {
            isEnable = true
            reset()
            include("arm64-v8a", "armeabi-v7a")
            isUniversalApk = false
        }
    }

    buildFeatures {
        viewBinding = true
        buildConfig = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
        isCoreLibraryDesugaringEnabled = true
    }

    kotlin {
        compilerOptions {
            jvmTarget.set(org.jetbrains.kotlin.gradle.dsl.JvmTarget.JVM_17)
        }
    }
}

androidComponents {
    onVariants { variant ->
        variant.instrumentation.transformClassesWith(
            UrlCodecBackportFactory::class.java,
            InstrumentationScope.ALL
        ) {}
    }
}

dependencies {
    coreLibraryDesugaring("com.android.tools:desugar_jdk_libs:2.1.4")

    // AndroidX Core & XML Views (Ultra-low RAM & APK size vs Flutter/Compose)
    implementation("androidx.core:core-ktx:1.15.0")
    implementation("androidx.appcompat:appcompat:1.7.0")
    implementation("com.google.android.material:material:1.12.0")
    implementation("androidx.constraintlayout:constraintlayout:2.2.0")
    implementation("androidx.recyclerview:recyclerview:1.3.2")
    implementation("androidx.fragment:fragment-ktx:1.8.5")
    implementation("androidx.documentfile:documentfile:1.0.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.8.7")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.8.7")

    // Coroutines for configurable Multi-Threaded Downloads
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.9.0")

    // Lightweight HTTP Client (HTTP/2, Connection Pooling, Range Requests)
    implementation("com.squareup.okhttp3:okhttp:4.12.0")

    // Room SQLite for Download History & Multi-Thread Chunk Resume State
    val roomVersion = "2.6.1"
    implementation("androidx.room:room-runtime:$roomVersion")
    implementation("androidx.room:room-ktx:$roomVersion")
    ksp("androidx.room:room-compiler:$roomVersion")

    // Lightweight Image Loading (Thumbnails)
    implementation("io.coil-kt:coil:2.7.0")

    // Media3 ExoPlayer (Lightweight Built-in Player)
    implementation("androidx.media3:media3-exoplayer:1.5.1")
    implementation("androidx.media3:media3-ui:1.5.1")

    // Open-Source Extraction Engine (NewPipeExtractor v0.26.5 with PO Token support)
    implementation("com.github.TeamNewPipe:NewPipeExtractor:v0.26.5")
}
