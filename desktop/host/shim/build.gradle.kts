// Desktop versions of the Android classes extensions use, written for Sumika: no file of the Android SDK
// is needed. Pictures, text and settings work; what needs an Android screen or browser says it does not.
plugins {
    `java-library`
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
}
