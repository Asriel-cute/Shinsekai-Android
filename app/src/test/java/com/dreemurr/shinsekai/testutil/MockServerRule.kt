package com.dreemurr.shinsekai.testutil

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import org.junit.rules.ExternalResource

// MockWebServer 生命周期规则：每个用例自动启动与关闭，并提供文本响应快捷入队。
class MockServerRule : ExternalResource() {

    lateinit var server: MockWebServer
        private set

    override fun before() {
        server = MockWebServer()
        server.start()
    }

    override fun after() {
        server.close()
    }

    fun enqueue(body: String, code: Int = 200) {
        server.enqueue(MockResponse.Builder().code(code).body(body).build())
    }
}
