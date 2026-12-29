package edu.bistu.cs4029.ibistu

import edu.bistu.cs4029.ibistu.login.AuthException
import edu.bistu.cs4029.ibistu.login.BistuLogin
import edu.bistu.cs4029.ibistu.login.LoginLogger
import edu.bistu.cs4029.ibistu.testing.MockResponses
import edu.bistu.cs4029.ibistu.testing.MockServerTestRule
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

/**
 * BISTU SSO 登录流程的仪器测试。
 *
 * 使用 MockWebServer 模拟 SSO 服务端响应，验证登录全流程的解析逻辑。
 * 登录页 priming 响应必须携带 `Set-Cookie: COOKIE_INFO=...`（含 flowKey），
 * 否则 [BistuLogin] 会按“拿不到 flowKey”处理。
 */
class LoginInstrumentedTest {

    @get:Rule
    val server = MockServerTestRule()

    private val testLogger = object : LoginLogger {
        override fun debug(msg: String) { println("[TEST] $msg") }
        override fun info(msg: String) { println("[TEST] $msg") }
        override fun warn(msg: String) { println("[TEST] $msg") }
        override fun error(msg: String) { println("[TEST] $msg") }
    }

    /** MockWebServer 地址作为 SSO 基地址，使 COOKIE_INFO 的 domain 与 ssoBase 匹配。 */
    private fun mockSsoBase(): String = server.baseUrl.toString().trimEnd('/')

    private fun newLogin(): BistuLogin = BistuLogin(
        logger = testLogger,
        injectedRedirectClient = server.newRedirectClient(),
        injectedClient = server.newClient(),
        ssoBase = mockSsoBase()
    )

    // ── 登录成功 ──────────────────────────────────────────────

    @Test
    fun fullLogin_success() = runTest {
        // getPublicKey: 1) redirectClient GET /login?service=...（下发 COOKIE_INFO）→ 2) /api/reset/rules
        server.enqueueJson("{}", MockResponses.COOKIE_INFO_COOKIE)
        server.enqueueJson(MockResponses.PUBLIC_KEY_RESPONSE)
        // infoQuery
        server.enqueueJson(MockResponses.INFO_QUERY_RESPONSE)
        // login
        server.enqueueJson(MockResponses.LOGIN_SUCCESS_RESPONSE)
        // casLogin
        server.enqueueJson("{}")

        val login = newLogin()

        val result = login.fullLogin("114514", "testPassword")

        assertTrue("Login should succeed", result.isSuccess)
        assertEquals(666666, result.code)
        assertEquals("登录成功", result.message)
        assertNotNull(result.serviceUrl)

        val primingRequest = server.mockWebServer.takeRequest()
        val rulesRequest = server.mockWebServer.takeRequest()
        val infoQueryRequest = server.mockWebServer.takeRequest()
        val loginRequest = server.mockWebServer.takeRequest()
        val casLoginRequest = server.mockWebServer.takeRequest()

        assertEquals("/login", primingRequest.url.encodedPath)
        assertEquals("/api/reset/rules", rulesRequest.url.encodedPath)
        assertTrue(
            "info-query 请求必须携带 COOKIE_INFO 中的 flowKey，实际为: ${infoQueryRequest.body?.utf8()}",
            infoQueryRequest.body?.utf8().orEmpty().contains(MockResponses.TEST_FLOW_KEY)
        )
        assertTrue(
            "登录请求必须携带 COOKIE_INFO 中的 flowKey，实际为: ${loginRequest.body?.utf8()}",
            loginRequest.body?.utf8().orEmpty().contains(MockResponses.TEST_FLOW_KEY)
        )
        assertEquals("/login", casLoginRequest.url.encodedPath)
    }

    // ── 登录失败 ──────────────────────────────────────────────

    @Test
    fun fullLogin_failure() = runTest {
        // getPublicKey
        server.enqueueJson("{}", MockResponses.COOKIE_INFO_COOKIE)
        server.enqueueJson(MockResponses.PUBLIC_KEY_RESPONSE)
        // infoQuery
        server.enqueueJson(MockResponses.INFO_QUERY_RESPONSE)
        // login (fails → casLogin skipped)
        server.enqueueJson(MockResponses.LOGIN_FAILURE_RESPONSE)

        val login = newLogin()

        val result = login.fullLogin("bad_user", "wrong_pwd")

        assertFalse("Login should fail", result.isSuccess)
        assertEquals(170002, result.code)
        assertEquals(null, login.getCookie("COOKIE_INFO"))

        // 用户在同一页面重试时，如果 SSO 未下发新凭据，不得用旧值继续提交。
        server.enqueueJson("{}")
        server.enqueueJson("{}")
        val retry = runCatching { login.fullLogin("bad_user", "corrected_pwd") }
        assertTrue(retry.exceptionOrNull() is AuthException)
        assertEquals(6, server.mockWebServer.requestCount)
        repeat(4) { server.mockWebServer.takeRequest() }
        repeat(2) {
            val request = server.mockWebServer.takeRequest()
            assertEquals("/login", request.url.encodedPath)
            assertFalse(request.headers["Cookie"].orEmpty().contains("COOKIE_INFO"))
        }
    }

    // ── flowKey 失效后自动恢复 ────────────────────────────────

    @Test
    fun fullLogin_retriesOnce_whenServerSaysFlowkeyMissing() = runTest {
        // 第一次登录流程
        server.enqueueJson("{}", MockResponses.COOKIE_INFO_COOKIE)   // priming
        server.enqueueJson(MockResponses.PUBLIC_KEY_RESPONSE)        // /api/reset/rules
        server.enqueueJson(MockResponses.INFO_QUERY_RESPONSE)        // /info-query
        server.enqueueJson(MockResponses.FLOWKEY_MISSING_RESPONSE)   // 第一次登录：Flowkey未找到
        // 自动重新 priming 后重试登录
        server.enqueueJson("{}", MockResponses.COOKIE_INFO_COOKIE)   // 重新 priming
        server.enqueueJson(MockResponses.LOGIN_SUCCESS_RESPONSE)     // 重试登录成功
        server.enqueueJson("{}")                                     // casLogin

        val login = newLogin()

        val result = login.fullLogin("114514", "testPassword")

        assertTrue("flowKey 失效后应自动重试并成功，实际: ${result.code}", result.isSuccess)
        assertEquals("应重试一次登录", 7, server.mockWebServer.requestCount)
    }

    // ── flowKey 缺失时给出明确错误 ────────────────────────────

    @Test
    fun fullLogin_failsWithClearMessage_whenCookieInfoNeverDelivered() {
        // 两次 priming 都不下发 COOKIE_INFO（模拟已登录/被拦截等拿不到 flowKey 的情况）
        server.enqueueJson("{}")
        server.enqueueJson("{}")

        val login = newLogin()

        val exception = assertThrows(AuthException::class.java) {
            runBlocking { login.fullLogin("114514", "testPassword") }
        }

        assertTrue(
            "异常信息应说明 flowKey/COOKIE_INFO 缺失，实际: ${exception.message}",
            exception.message.orEmpty().contains("flowKey", ignoreCase = true)
        )
        assertEquals(2, server.mockWebServer.requestCount)
    }

    // ── 单独获取公钥 ──────────────────────────────────────────

    @Test
    fun getPublicKey_parsesCorrectly() = runTest {
        // getPublicKey 发送 2 个请求：redirect prime + rules
        server.enqueueJson("{}", MockResponses.COOKIE_INFO_COOKIE)
        server.enqueueJson(MockResponses.PUBLIC_KEY_RESPONSE)

        val login = newLogin()

        val publicKey = login.getPublicKey()

        assertEquals(
            "BHGxY2MkSYNhEEwqNHpo2L4KQHNaJ4/r6lVKOWnKxHNfnE5OV/Rg+6qP+oNp0Q5PYNx8p0BBqDRfZxkAL9gO3As=",
            publicKey
        )
    }

    // ── encryptPassword 不依赖网络 ────────────────────────────

    @Test
    fun encryptPassword_producesBase64Output() {
        val login = BistuLogin(logger = testLogger)

        val encrypted = login.encryptPassword(
            "password123",
            "BHGxY2MkSYNhEEwqNHpo2L4KQHNaJ4/r6lVKOWnKxHNfnE5OV/Rg+6qP+oNp0Q5PYNx8p0BBqDRfZxkAL9gO3As="
        )

        assertNotNull(encrypted)
        assertTrue("Encrypted password should be non-empty Base64", encrypted.isNotBlank())
        // Base64 只包含合法字符
        assertTrue(encrypted.matches(Regex("^[A-Za-z0-9+/=]+$")))
    }
}
