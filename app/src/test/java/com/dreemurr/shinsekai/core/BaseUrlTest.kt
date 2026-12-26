package com.dreemurr.shinsekai.core

import org.junit.Assert.assertEquals
import org.junit.Test

class BaseUrlTest {

    @Test
    fun keepsExplicitSchemeAndAppendsTrailingSlash() {
        assertEquals("https://api.example.com/", normalizeBaseUrl("https://api.example.com"))
        assertEquals("https://api.example.com/v1/", normalizeBaseUrl("https://api.example.com/v1"))
        assertEquals("https://api.example.com/v1/", normalizeBaseUrl("https://api.example.com/v1/"))
        assertEquals("HTTP://LocalHost:8080/", normalizeBaseUrl("HTTP://LocalHost:8080"))
        assertEquals("http://a.b/", normalizeBaseUrl(" http://a.b "))
    }

    @Test
    fun bareHostsDefaultToHttps() {
        assertEquals("https://api.example.com/", normalizeBaseUrl("api.example.com"))
        assertEquals("https://api.example.com:8080/v1/", normalizeBaseUrl("api.example.com:8080/v1"))
    }

    @Test
    fun localHostsDefaultToHttp() {
        assertEquals("http://localhost/", normalizeBaseUrl("localhost"))
        assertEquals("http://localhost:11434/", normalizeBaseUrl("localhost:11434"))
        assertEquals("http://LocalHost:8080/v1/", normalizeBaseUrl("LocalHost:8080/v1"))
        assertEquals("http://192.168.1.5:8080/v1/", normalizeBaseUrl("192.168.1.5:8080/v1"))
        assertEquals("http://[::1]:8080/", normalizeBaseUrl("[::1]:8080"))
    }

    @Test
    fun emptyInputStaysEmpty() {
        assertEquals("", normalizeBaseUrl(""))
        assertEquals("", normalizeBaseUrl("   "))
    }
}
