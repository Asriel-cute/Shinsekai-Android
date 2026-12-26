package com.dreemurr.shinsekai.update

import com.dreemurr.shinsekai.testutil.MockServerRule
import com.dreemurr.shinsekai.testutil.assertInstanceOf
import kotlinx.coroutines.runBlocking
import mockwebserver3.MockWebServer
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test

class UpdateRepositoryTest {

    @get:Rule
    val mock = MockServerRule()

    private val server get() = mock.server

    private fun repo(localVersion: String = "v1.0.7") =
        UpdateRepository(pageUrl = server.url("/shinsekai/").toString(), localVersion = localVersion)

    private fun page(version: String? = "v1.0.8", apkUrl: String? = "downloads/Shinsekai-Android.apk"): String = buildString {
        append("<html><head><script>\n")
        if (version != null) append("const APP_VERSION = \"$version\";\n")
        if (apkUrl != null) append("const APK_URL = \"$apkUrl\";\n")
        append("</script></head><body>download</body></html>")
    }

    @Test
    fun newerServerVersionReturnsLatestWithAbsoluteApkUrl(): Unit = runBlocking {
        mock.enqueue(page(version = "v1.0.8"))
        val result = repo().checkForUpdate()
        assertEquals(
            UpdateCheckResult.Latest(
                versionName = "v1.0.8",
                downloadUrl = server.url("/shinsekai/downloads/Shinsekai-Android.apk").toString(),
            ),
            result,
        )
        val request = server.takeRequest()
        assertEquals("GET", request.method)
        assertEquals("/shinsekai/", request.target)
    }

    @Test
    fun serverNotHigherThanLocalReportsUpToDate(): Unit = runBlocking {
        val cases = listOf(
            Triple("v1.0.7", "v1.0.7", false),
            Triple("v1.0.6", "v1.0.7", false),
            Triple("1.0.7", "v1.0.7", false),
            Triple("v1.0.7.0", "v1.0.7", false),
            Triple("v1.0.0", "v1.0", false),
            Triple("v1.0.10", "v1.0.9", true),
            Triple("v2", "v1.9.9", true),
            Triple("V1.0.8", "v1.0.7", true),
        )
        for ((serverVersion, localVersion, newer) in cases) {
            mock.enqueue(page(version = serverVersion))
            val result = repo(localVersion).checkForUpdate()
            if (newer) {
                assertEquals(serverVersion, assertInstanceOf(UpdateCheckResult.Latest::class.java, result).versionName)
            } else {
                assertEquals("$serverVersion vs $localVersion should be UpToDate", UpdateCheckResult.UpToDate, result)
            }
            server.takeRequest()
        }
    }

    @Test
    fun apkUrlResolvesAbsoluteRootRelativeAndFallback(): Unit = runBlocking {
        mock.enqueue(page(apkUrl = "https://cdn.example.com/app.apk"))
        assertEquals(
            "https://cdn.example.com/app.apk",
            assertInstanceOf(UpdateCheckResult.Latest::class.java, repo().checkForUpdate()).downloadUrl,
        )
        server.takeRequest()

        mock.enqueue(page(apkUrl = "/other/app.apk"))
        assertEquals(
            server.url("/other/app.apk").toString(),
            assertInstanceOf(UpdateCheckResult.Latest::class.java, repo().checkForUpdate()).downloadUrl,
        )
        server.takeRequest()

        mock.enqueue(page(apkUrl = null))
        assertEquals(
            server.url("/shinsekai/downloads/Shinsekai-Android.apk").toString(),
            assertInstanceOf(UpdateCheckResult.Latest::class.java, repo().checkForUpdate()).downloadUrl,
        )
        server.takeRequest()
    }

    @Test
    fun parseFailuresReturnChineseReasons(): Unit = runBlocking {
        mock.enqueue(page(version = null))
        assertEquals(UpdateCheckResult.Failure("版本信息解析失败"), repo().checkForUpdate())
        server.takeRequest()

        mock.enqueue(page(version = "abc"))
        assertEquals(UpdateCheckResult.Failure("服务器版本格式错误"), repo().checkForUpdate())
        server.takeRequest()

        mock.enqueue(page(version = "v1.x"))
        assertEquals(UpdateCheckResult.Failure("服务器版本格式错误"), repo().checkForUpdate())
        server.takeRequest()

        mock.enqueue(page(version = "v"))
        assertEquals(UpdateCheckResult.Failure("服务器版本格式错误"), repo().checkForUpdate())
        server.takeRequest()

        mock.enqueue(page(version = "v1.0.8"))
        assertEquals(UpdateCheckResult.Failure("本机版本格式错误"), repo(localVersion = "bad").checkForUpdate())
        server.takeRequest()
    }

    @Test
    fun httpAndNetworkFailuresReturnReasons(): Unit = runBlocking {
        mock.enqueue("error", code = 500)
        assertEquals(UpdateCheckResult.Failure("服务器响应异常（HTTP 500）"), repo().checkForUpdate())
        server.takeRequest()

        mock.enqueue("")
        assertEquals(UpdateCheckResult.Failure("服务器返回空响应"), repo().checkForUpdate())
        server.takeRequest()

        val dead = MockWebServer()
        dead.start()
        val deadUrl = dead.url("/shinsekai/").toString()
        dead.close()
        val unreachable = UpdateRepository(pageUrl = deadUrl).checkForUpdate()
        assertEquals(UpdateCheckResult.Failure("网络连接失败，请检查网络"), unreachable)
    }
}
