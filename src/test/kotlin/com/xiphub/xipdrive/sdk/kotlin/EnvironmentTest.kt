package com.xiphub.xipdrive.sdk.kotlin

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

/**
 * No credential reaches a spec: scripts/test.sh takes every variable shaped like one from the
 * environment before a spec runs, and this holds that none is left. Only names are read.
 */
class EnvironmentTest {

    @Test
    fun noVariableShapedLikeACredentialIsLeft() {
        val credential = Regex(
            "^XIPDRIVE_|TOKEN|SECRET|PASSWORD|CREDENTIAL|AUTH|APIKEY|API_KEY|_KEYS?\$|COOKIE|PRIVATE",
        )

        val left = System.getenv().keys.filter { credential.containsMatchIn(it.uppercase()) }.sorted()

        assertEquals(emptyList<String>(), left)
    }
}
