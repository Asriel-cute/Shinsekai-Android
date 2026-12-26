package com.dreemurr.shinsekai.testutil

import org.junit.Assert.assertTrue

// 断言为指定类型并返回强转结果，替代 assertTrue(x is T) + as T（JUnit 4.13 无 assertInstanceOf）。
fun <T> assertInstanceOf(type: Class<T>, value: Any?): T {
    assertTrue("expected ${type.simpleName} but was $value", type.isInstance(value))
    @Suppress("UNCHECKED_CAST")
    return value as T
}
