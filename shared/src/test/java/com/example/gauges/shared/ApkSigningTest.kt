package com.example.gauges.shared

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ApkSigningTest {
    @Test fun acceptsSameKeyAndForwardRotation() {
        assertTrue(ApkSigning.isForwardLineage("a", "a", emptyList(), emptyList()))
        assertTrue(ApkSigning.isForwardLineage("a", "b", emptyList(), listOf("a", "b")))
        assertTrue(ApkSigning.isForwardLineage("b", "c", listOf("a", "b"), listOf("a", "b", "c")))
    }

    @Test fun rejectsUnrelatedKeysForksAndRollbackToAncestor() {
        assertFalse(ApkSigning.isForwardLineage("a", "b", emptyList(), emptyList()))
        assertFalse(ApkSigning.isForwardLineage("b", "a", listOf("a", "b"), listOf("a")))
        assertFalse(ApkSigning.isForwardLineage("b", "c", listOf("a", "b"), listOf("x", "b", "c")))
        assertFalse(ApkSigning.isForwardLineage("a", "b", listOf("a"), listOf("a", "a", "b")))
    }
}
