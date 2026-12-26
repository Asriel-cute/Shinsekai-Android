package com.dreemurr.shinsekai.chat

import org.junit.Assert.assertEquals
import org.junit.Test

class TokenEstimatorTest {

    @Test
    fun estimatesByCharacterClass() {
        assertEquals(0, TokenEstimator.estimate(""))
        assertEquals(3, TokenEstimator.estimate("你好呀"))
        assertEquals(1, TokenEstimator.estimate("あ")) // 假名按 1
        assertEquals(1, TokenEstimator.estimate("한")) // 谚文按 1
        assertEquals(1, TokenEstimator.estimate("abc")) // 0.9 四舍五入
        assertEquals(1, TokenEstimator.estimate("é")) // 其它 0.6
        assertEquals(2, TokenEstimator.estimate("abcdef")) // 1.8 → 2
    }

    @Test
    fun entryTokensAddsOverhead() {
        assertEquals(4, TokenEstimator.entryTokens(""))
        assertEquals(7, TokenEstimator.entryTokens("你好呀"))
    }
}
