// Desktop versions of the Android classes extensions use, written for Sumika: no file of the Android SDK
// is needed. Pictures, text, settings and web pages work; what needs an Android screen says it does not.
plugins {
    `java-library`
}

java {
    toolchain { languageVersion.set(JavaLanguageVersion.of(17)) }
}
