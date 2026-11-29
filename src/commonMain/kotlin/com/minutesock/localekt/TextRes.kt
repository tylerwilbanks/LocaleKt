package com.minutesock.localekt

/** Opt in a top-level TextTemplate enum to LocaleKt's Gradle resource-factory generator. */
@Target(AnnotationTarget.CLASS)
@Retention(AnnotationRetention.SOURCE)
annotation class TextRes
