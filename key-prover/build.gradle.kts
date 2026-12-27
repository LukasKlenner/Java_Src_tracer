// The only part of the tracer that runs KeY (KeyProver). It depends on the KeY JAR in tools/key, which must not be on
// the classpath of the tracer: the JAR bundles a fork of JavaParser that clashes with the JavaParser of instrumenter,
// shared and key-annotater. installDist puts both JARs into build/install/key-prover/lib, which
// srctracer.tools.KeY puts on the classpath of a separate java process.
plugins {
    application
}

java {
    toolchain {
        languageVersion.set(JavaLanguageVersion.of(21))
    }
}

application {
    mainClass.set("srctracer.keyprover.KeyProver")
}

dependencies {
    implementation(fileTree(rootDir.resolve("tools/key")) { include("key*exe*.jar") })
}
