package com.usemagpie.app

import com.usemagpie.app.core.PanelApi
import com.usemagpie.app.core.ProviderApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [ProviderApi] 的 JSON 解码单测。
 *
 * 直接用生产用的 [PanelApi.json]（ignoreUnknownKeys + isLenient）解析真实形状的
 * `/api/providers` 响应，验证：
 *  - 正常字段取值正确；
 *  - 缺字段走 data class 默认值；
 *  - 未知字段被忽略（magpie 升级加字段不炸）；
 *  - [ProviderApi.P.title] 的兜底逻辑（name 为空时用 id）。
 *
 * 不联网、不碰 Context —— 只测 @Serializable 数据模型 + 共享 Json 配置。
 */
class ProviderApiDecodeTest {

    private fun decode(body: String): ProviderApi.Resp =
        PanelApi.json.decodeFromString<ProviderApi.Resp>(body)

    @Test
    fun `decodes full provider list in order`() {
        val body = """
            {
              "providers": [
                {"id":"openai-main","name":"OpenAI Main","host":"https://api.openai.com",
                 "preset":"openai","off":false,"ready":true,"billingKind":"payg",
                 "icon":"openai.png","unredacted":false},
                {"id":"local-ollama","name":"Ollama","host":"http://127.0.0.1:11434",
                 "preset":"custom","off":true,"ready":true,"billingKind":"plan"}
              ],
              "presets": [{"id":"openai"}],
              "gateway": {"addr":"127.0.0.1:3425"}
            }
        """.trimIndent()

        val resp = decode(body)
        assertEquals(2, resp.providers.size)

        val first = resp.providers[0]
        assertEquals("openai-main", first.id)
        assertEquals("OpenAI Main", first.name)
        assertEquals("https://api.openai.com", first.host)
        assertEquals("openai", first.preset)
        assertEquals("payg", first.billingKind)
        assertFalse(first.off)
        assertTrue(first.ready)
        assertEquals("openai.png", first.icon)
        assertFalse(first.unredacted)

        val second = resp.providers[1]
        assertEquals("local-ollama", second.id)
        assertEquals("custom", second.preset)
        assertEquals("plan", second.billingKind)
        assertTrue(second.off)
        // 顶层 presets / gateway 这类未声明字段必须被忽略，不抛异常
        assertNull(second.error)
    }

    @Test
    fun `unknown fields are ignored`() {
        val body = """
            {"providers":[
              {"id":"p1","name":"P1","host":"h","preset":"x",
               "billingKind":"plan","brandNewField":123,"anotherOne":{"a":1}}
            ]}
        """.trimIndent()

        val resp = decode(body)
        assertEquals(1, resp.providers.size)
        assertEquals("p1", resp.providers[0].id)
        assertEquals("plan", resp.providers[0].billingKind)
    }

    @Test
    fun `missing fields fall back to defaults`() {
        // 只给 id，其余全缺
        val resp = decode("""{"providers":[{"id":"bare"}]}""")
        val p = resp.providers.single()
        assertEquals("bare", p.id)
        assertEquals("", p.name)
        assertEquals("", p.host)
        assertEquals("", p.preset)
        assertNull(p.billingKind)
        assertFalse(p.off)
        assertFalse(p.ready)
        assertNull(p.error)
        assertNull(p.icon)
        assertFalse(p.unredacted)
    }

    @Test
    fun `empty bodies decode to empty list`() {
        assertEquals(0, decode("{}").providers.size)
        assertEquals(0, decode("""{"providers":[]}""").providers.size)
    }

    @Test
    fun `title uses name but falls back to id when blank`() {
        val resp = decode("""{"providers":[{"id":"p1","name":"Friendly"},{"id":"p2","name":""}]}""")
        assertEquals("Friendly", resp.providers[0].title)
        assertEquals("p2", resp.providers[1].title)
    }

    @Test
    fun `error and icon decode when present`() {
        val resp = decode("""{"providers":[{"id":"p","error":"401 invalid key","icon":"x.png"}]}""")
        assertEquals("401 invalid key", resp.providers.single().error)
        assertEquals("x.png", resp.providers.single().icon)
    }
}
