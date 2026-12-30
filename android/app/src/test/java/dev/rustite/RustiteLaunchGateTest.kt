package dev.rustite

import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class RustiteLaunchGateTest {
    @Before
    fun resetGateBeforeTest() {
        RustiteLaunchGate.revoke()
    }

    @After
    fun resetGateAfterTest() {
        RustiteLaunchGate.revoke()
    }

    @Test
    fun grantOpensTheInProcessSession() {
        RustiteLaunchGate.grant()

        assertTrue(RustiteLaunchGate.isGranted())
    }

    @Test
    fun revokeClosesAnPreviouslyGrantedSession() {
        RustiteLaunchGate.grant()

        RustiteLaunchGate.revoke()

        assertFalse(RustiteLaunchGate.isGranted())
    }

    @Test
    fun newTestSessionStartsRevoked() {
        RustiteLaunchGate.revoke()

        assertFalse(RustiteLaunchGate.isGranted())
    }
}
