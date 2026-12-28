package com.prudii.mail

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/** The unit tests run without R8, so the rules that the release and schnell builds depend on are checked as text. */
class ProguardRulesTest {
    private val rules = File("proguard-rules.pro").readLines().map { it.trim() }.filterNot { it.startsWith("#") }

    @Test
    fun errorClassesKeepTheirNamesBecauseTheLogsNameThem() {
        assertTrue(rules.any { it.replace(Regex("\\s+"), " ") == "-keepnames class * extends java.lang.Throwable" })
    }
}
