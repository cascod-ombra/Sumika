// Fake hostile extension used only by the sandbox self-test.
plugins {
    java
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
}
