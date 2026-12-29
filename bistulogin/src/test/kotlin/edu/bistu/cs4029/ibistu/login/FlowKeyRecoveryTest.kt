package edu.bistu.cs4029.ibistu.login

import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import okhttp3.Cookie
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.net.URLEncoder
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/**
 * flowKey 获取/恢复流程的回归测试。
 *
 * 通过本地 HTTP 服务器模拟 BISTU SSO，覆盖：
 *  - priming 正常下发 `COOKIE_INFO` → flowKey 被带入 info-query / 登录请求；
 *  - priming 首次未下发 → 自动带缓存破坏参数重试一次；
 *  - priming 始终未下发 → 抛出明确的 [AuthException]，而不是把空 flowKey 发给服务端；
 *  - 服务端返回 flowKey 失效错误码 → 重新 priming 后重试登录一次；
 *  - 已持有有效 TGC 时跳过密码登录，直接建立业务 session。
 */
class FlowKeyRecoveryTest {

    private lateinit var server: MockSsoServer
    private lateinit var login: BistuLogin

    @Before
    fun setUp() {
        server = MockSsoServer()
        server.start()
        val client = rewritingClient(server.port)
        login = BistuLogin(
            injectedRedirectClient = client,
            injectedClient = client,
            ssoBase = server.baseUrl
        )
    }

    @After
    fun tearDown() {
        server.stop()
    }

    @Test
    fun passwordFailure_discardsCookieAndRequiresNewFlowKey() = runBlocking {
        server.primingCookie = { attempt ->
            when (attempt) {
                1 -> MockSsoServer.cookieInfoHeader("flow.used")
                3 -> MockSsoServer.cookieInfoHeader("flow.fresh")
                else -> null
            }
        }
        server.loginResponses = listOf("""{"code":100001,"msg":"密码错误"}""", MockSsoServer.LOGIN_SUCCESS)

        assertEquals(100001, login.fullLogin("student", "wrong").code)
        assertEquals(null, login.getCookie("COOKIE_INFO"))
        assertTrue(login.fullLogin("student", "correct").isSuccess)
        assertEquals(3, server.primingCount.get())
        assertTrue(server.infoQueryBodies.last().contains("flow.fresh"))
        assertTrue(server.loginBodies.last().contains("flow.fresh"))
        assertEquals(null, login.getCookie("COOKIE_INFO"))
    }

    @Test
    fun restoreCookies_ignoresLegacyFlowKey() = runBlocking {
        val stale = Cookie.Builder().name("COOKIE_INFO").value("stale").hostOnlyDomain("127.0.0.1").build()
        val storage = InMemoryCookieStorage(listOf(stale))
        val restored = BistuLogin(cookieStorage = storage)
        restored.restoreCookies()
        assertEquals(null, restored.getCookie("COOKIE_INFO"))
        assertTrue(!restored.hasSavedCookies())
    }

    // ── 正常路径 ─────────────────────────────────────────────

    @Test
    fun getPublicKeyThenInfoQuery_carriesFlowKey() = runBlocking {
        server.primingCookie = { MockSsoServer.cookieInfoHeader("flow.primary") }

        val publicKey = login.getPublicKey()
        assertEquals(MockSsoServer.PUBLIC_KEY, publicKey)

        val infoQuery = login.infoQuery()
        assertEquals(160004, infoQuery.optInt("code"))
        assertEquals(1, server.primingCount.get())
        assertTrue(
            "info-query 必须携带 priming 下发的 flowKey，实际为: ${server.infoQueryBodies.single()}",
            server.infoQueryBodies.single().contains("\"flowKey\":\"flow.primary\"")
        )
    }

    // ── priming 重试 ─────────────────────────────────────────

    @Test
    fun getPublicKey_retriesPriming_whenFirstResponseHasNoCookieInfo() = runBlocking {
        // 第一次 priming 不下发 COOKIE_INFO，第二次才下发
        server.primingCookie = { attempt ->
            if (attempt >= 2) MockSsoServer.cookieInfoHeader("flow.retry") else null
        }

        login.getPublicKey()
        login.infoQuery()

        assertEquals("priming 应重试一次", 2, server.primingCount.get())
        assertTrue(
            "重试请求应带缓存破坏参数，实际: ${server.primingRequests.map { it.second }}",
            server.primingRequests[1].second.contains("_t=")
        )
        assertTrue(
            "info-query 必须携带重试后拿到的 flowKey，实际为: ${server.infoQueryBodies.single()}",
            server.infoQueryBodies.single().contains("\"flowKey\":\"flow.retry\"")
        )
    }

    @Test
    fun getPublicKey_throwsAuthException_whenFlowKeyNeverDelivered() {
        server.primingCookie = { null }

        val exception = assertThrows(AuthException::class.java) {
            runBlocking { login.getPublicKey() }
        }

        assertTrue(
            "异常信息应说明 flowKey/COOKIE_INFO 缺失，实际: ${exception.message}",
            exception.message.orEmpty().contains("flowKey", ignoreCase = true)
        )
        assertEquals("priming 最多重试一次", 2, server.primingCount.get())
        assertEquals("拿不到 flowKey 时不应继续请求公钥接口", 0, server.resetRulesCount.get())
    }

    // ── 登录层 flowKey 失效恢复 ──────────────────────────────

    @Test
    fun login_reprimesAndRetriesOnce_whenServerSaysFlowkeyMissing() = runBlocking {
        server.primingCookie = { MockSsoServer.cookieInfoHeader("flow.$it") }
        // 第一次登录返回 flowKey 未找到；重新 priming 后第二次登录成功
        server.loginResponses = listOf(
            """{"code":180040,"msg":"Flowkey未找到","data":null}""",
            MockSsoServer.LOGIN_SUCCESS
        )

        val result = login.fullLogin("2023011211", "secret")

        assertTrue("登录应成功，实际: ${result.code} ${result.message}", result.isSuccess)
        assertEquals("登录失败后应重试一次", 2, server.loginCount.get())
        assertEquals("重试前应重新获取 flowKey", 2, server.primingCount.get())
        assertTrue(
            "重试的登录请求应携带新的 flowKey，实际为: ${server.loginBodies.last()}",
            server.loginBodies.last().contains("\"flowKey\":\"flow.2\"")
        )
    }

    // ── 已登录（TGC 有效）────────────────────────────────────

    @Test
    fun fullLogin_skipsPasswordLogin_whenTgcAlreadyValid() = runBlocking {
        val storage = InMemoryCookieStorage(
            listOf(
                Cookie.Builder()
                    .name("TGC")
                    .value("TGT-test-token")
                    .hostOnlyDomain("127.0.0.1")
                    .path("/")
                    .build()
            )
        )
        val client = rewritingClient(server.port)
        val tgcLogin = BistuLogin(
            cookieStorage = storage,
            injectedRedirectClient = client,
            injectedClient = client,
            ssoBase = server.baseUrl
        )
        tgcLogin.restoreCookies()

        val result = tgcLogin.fullLogin("2023011211", "secret")

        assertTrue("已登录时应直接返回成功，实际: ${result.code} ${result.message}", result.isSuccess)
        assertEquals("已登录时不应再次密码登录", 0, server.loginCount.get())
        assertEquals("已登录时不应再获取公钥/flowKey", 0, server.primingCount.get())
        assertEquals("已登录时不应请求 /api/reset/rules", 0, server.resetRulesCount.get())
        assertTrue("已登录后应持久化 cookie", storage.saved.any { it.name == "TGC" })
    }

    // ── 辅助 ─────────────────────────────────────────────────

    /** 把所有非本地请求重写到本地模拟服务器（模拟 redirect 到真实业务系统）。 */
    private fun rewritingClient(port: Int): OkHttpClient =
        OkHttpClient.Builder()
            .addInterceptor(object : Interceptor {
                override fun intercept(chain: Interceptor.Chain): okhttp3.Response {
                    val request = chain.request()
                    val url = request.url
                    if (url.host == "127.0.0.1") {
                        return chain.proceed(request)
                    }
                    val rewritten = request.newBuilder()
                        .url(
                            url.newBuilder()
                                .scheme("http")
                                .host("127.0.0.1")
                                .port(port)
                                .build()
                        )
                        .build()
                    return chain.proceed(rewritten)
                }
            })
            .build()

    /** 内存版 [CookieStorage]。 */
    private class InMemoryCookieStorage(
        private var cookies: List<Cookie> = emptyList()
    ) : CookieStorage {
        var saved: List<Cookie> = emptyList()
            private set

        override suspend fun loadAll(): List<Cookie> = cookies
        override suspend fun saveAll(cookies: List<Cookie>) {
            saved = cookies
        }

        override suspend fun clearAll() {
            cookies = emptyList()
        }
    }
}

/**
 * 最小可用的 BISTU SSO 模拟服务器。
 *
 * 路由：
 *  - `GET /login?service=<uc-login>`：登录页 priming，按 [primingCookie] 决定是否下发 COOKIE_INFO；
 *  - `GET /login?service=<jwxt>`：已登录校验/业务 session，返回带 ticket 的 302；
 *  - `GET /api/reset/rules`：SM2 公钥；
 *  - `POST /info-query`、`POST /username-password/login`：记录请求体并按脚本返回。
 */
private class MockSsoServer {
    companion object {
        const val PUBLIC_KEY =
            "BHGxY2MkSYNhEEwqNHpo2L4KQHNaJ4/r6lVKOWnKxHNfnE5OV/Rg+6qP+oNp0Q5PYNx8p0BBqDRfZxkAL9gO3As="
        const val LOGIN_SUCCESS =
            """{"code":666666,"msg":"登录成功","data":{"service":"https://uc.bistu.edu.cn/api/login"}}"""
        const val INFO_QUERY_SUCCESS = """{"code":160004,"msg":"MFA/Captcha信息查询","data":{}}"""

        fun cookieInfoHeader(flowKey: String): String {
            val json = """{"code":600901,"msg":"没找到TGC","data":{"flowKey":"$flowKey"}}"""
            return "COOKIE_INFO=${URLEncoder.encode(json, "UTF-8")}; Path=/; HttpOnly"
        }
    }

    private val httpServer = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    val port: Int get() = httpServer.address.port
    val baseUrl: String get() = "http://127.0.0.1:$port"

    val primingCount = AtomicInteger()
    val loginCount = AtomicInteger()
    val resetRulesCount = AtomicInteger()
    val infoQueryBodies = CopyOnWriteArrayList<String>()
    val loginBodies = CopyOnWriteArrayList<String>()
    val primingRequests = CopyOnWriteArrayList<Pair<String, String>>() // pathWithQuery, query

    /** 第 [attempt] 次（从 1 开始）priming 返回的 Set-Cookie；null 表示不下发。 */
    var primingCookie: (Int) -> String? = { null }
    var loginResponses: List<String> = listOf(LOGIN_SUCCESS)

    fun start() = httpServer.start()

    fun stop() = httpServer.stop(0)

    private val publicKeyJson =
        """{"code":200,"msg":"操作成功","data":{"encrypt":{"algorithm":"sm2","publicKey":"$PUBLIC_KEY"}}}"""

    init {
        httpServer.createContext("/") { exchange ->
            val path = exchange.requestURI.path
            val query = exchange.requestURI.query ?: ""
            val body = exchange.requestBody.readBytes().toString(Charsets.UTF_8)

            var status = 200
            var payload: String
            val headers = mutableMapOf<String, String>()

            when {
                path == "/login" && query.contains("jwxt.bistu.edu.cn") -> {
                    status = 302
                    headers["Location"] = "${JWXT_ENDPOINT.casLoginUrl}?ticket=ST-test"
                    payload = ""
                }

                path == "/login" -> {
                    val attempt = primingCount.incrementAndGet()
                    primingRequests += (path + "?" + query) to query
                    payload = "<html>login</html>"
                    primingCookie(attempt)?.let { headers["Set-Cookie"] = it }
                }

                path == "/api/reset/rules" -> {
                    resetRulesCount.incrementAndGet()
                    payload = publicKeyJson
                }

                path == "/info-query" -> {
                    infoQueryBodies += body
                    payload = INFO_QUERY_SUCCESS
                }

                path == "/username-password/login" -> {
                    val attempt = loginCount.incrementAndGet()
                    loginBodies += body
                    payload = loginResponses.getOrElse(attempt - 1) { LOGIN_SUCCESS }
                }

                else -> payload = "<html>ok</html>"
            }

            val bytes = payload.toByteArray(Charsets.UTF_8)
            exchange.responseHeaders.add("Content-Type", "application/json; charset=utf-8")
            headers.forEach { (name, value) -> exchange.responseHeaders.add(name, value) }
            exchange.sendResponseHeaders(status, bytes.size.toLong())
            exchange.responseBody.use { it.write(bytes) }
        }
    }
}

