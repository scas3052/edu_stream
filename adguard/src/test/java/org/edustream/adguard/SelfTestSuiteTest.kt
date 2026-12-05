package org.edustream.adguard

import org.edustream.adguard.selftest.AdGuardSelfTest
import org.junit.Assert.assertTrue
import org.junit.Test

/** Runs the same scenario suite the app shows under Developer options > Ad blocker > Run self-test. */
class SelfTestSuiteTest {
    @Test
    fun everyScenarioPasses() {
        val results = AdGuardSelfTest(TestSupport.rulesJson).run()
        results.forEach { println((if (it.passed) "PASS " else "FAIL ") + "[${it.layer}] ${it.name} ${it.details}") }
        val failed = results.filterNot { it.passed }
        assertTrue("failed: " + failed.joinToString { "${it.name} ${it.details}" }, failed.isEmpty())
        assertTrue(results.size >= 20)
    }
}
