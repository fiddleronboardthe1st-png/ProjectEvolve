// LOCAL-ONLY stand-in for the few JUnit 4 pieces the tests use. NOT real JUnit; used only because Maven is unreachable here.
package org.junit

@Target(AnnotationTarget.FUNCTION) annotation class Test
@Target(AnnotationTarget.FUNCTION) annotation class Before
@Target(AnnotationTarget.FUNCTION) annotation class After

object Assert {
    @JvmStatic fun assertEquals(expected: Any?, actual: Any?) { if (expected != actual) throw AssertionError("expected:<$expected> but was:<$actual>") }
    @JvmStatic fun assertNotEquals(unexpected: Any?, actual: Any?) { if (unexpected == actual) throw AssertionError("did not expect:<$actual>") }
    @JvmStatic fun assertTrue(message: String, cond: Boolean) { if (!cond) throw AssertionError(message) }
    @JvmStatic fun assertTrue(cond: Boolean) { if (!cond) throw AssertionError("expected true") }
    @JvmStatic fun assertFalse(message: String, cond: Boolean) { if (cond) throw AssertionError(message) }
    @JvmStatic fun assertFalse(cond: Boolean) { if (cond) throw AssertionError("expected false") }
    @JvmStatic fun assertNull(message: String, o: Any?) { if (o != null) throw AssertionError("$message (was:<$o>)") }
    @JvmStatic fun assertNull(o: Any?) { if (o != null) throw AssertionError("expected null but was:<$o>") }
    @JvmStatic fun assertNotNull(message: String, o: Any?) { if (o == null) throw AssertionError(message) }
    @JvmStatic fun assertNotNull(o: Any?) { if (o == null) throw AssertionError("expected not null") }
    @JvmStatic fun fail(message: String) { throw AssertionError(message) }
}
