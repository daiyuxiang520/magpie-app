package com.usemagpie.app

import com.usemagpie.app.core.PanelApi
import com.usemagpie.app.core.PluginApi
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * [PluginApi] 的 JSON 解码单测。
 *
 * 用生产用 [PanelApi.json] 解析真实形状的 `/api/plugins` 响应，验证：
 *  - plugins 数组元素（spec/off/version/latest/providers/error/icon/ownName/package/auto/pinned）取值；
 *  - 顶层 bun / bunVersion / error / picker / mirror；
 *  - 缺字段走默认、未知字段被忽略；
 *  - [PluginApi.Entry.title]（ownName 优先，空白回退 spec）；
 *  - @SerialName("package") 映射到 pkg。
 */
class PluginApiDecodeTest {

    private fun decode(body: String): PluginApi.Resp =
        PanelApi.json.decodeFromString<PluginApi.Resp>(body)

    @Test
    fun `decodes full plugins response`() {
        val body = """
            {
              "plugins": [
                {"spec":"npm:@magpie/foo","off":false,"version":"1.2.3","latest":"1.3.0",
                 "providers":["openai","anthropic"],"error":null,"icon":"foo.png",
                 "ownName":"Foo","package":"@magpie/foo","auto":true,"pinned":false}
              ],
              "bun": true,
              "bunVersion": "1.4.2",
              "picker": false,
              "mirror": true
            }
        """.trimIndent()

        val resp = decode(body)
        assertEquals(1, resp.plugins.size)
        val e = resp.plugins.single()
        assertEquals("npm:@magpie/foo", e.spec)
        assertFalse(e.off)
        assertEquals("1.2.3", e.version)
        assertEquals("1.3.0", e.latest)
        assertEquals(listOf("openai", "anthropic"), e.providers)
        assertNull(e.error)
        assertEquals("foo.png", e.icon)
        assertEquals("Foo", e.ownName)
        assertEquals("@magpie/foo", e.pkg)   // @SerialName("package")
        assertTrue(e.auto)
        assertFalse(e.pinned)

        assertTrue(resp.bun)
        assertEquals("1.4.2", resp.bunVersion)
        assertFalse(resp.picker)
        assertTrue(resp.mirror)
    }

    @Test
    fun `minimal entry falls back to defaults`() {
        val resp = decode("""{"plugins":[{"spec":"github:owner/repo"}]}""")
        val e = resp.plugins.single()
        assertEquals("github:owner/repo", e.spec)
        assertFalse(e.off)
        assertNull(e.version)
        assertNull(e.latest)
        assertEquals(emptyList<String>(), e.providers)
        assertNull(e.error)
        assertNull(e.icon)
        assertNull(e.ownName)
        assertNull(e.pkg)
        assertFalse(e.auto)
        assertFalse(e.pinned)

        // 顶层缺省：bun=false，bunVersion=null
        assertFalse(resp.bun)
        assertNull(resp.bunVersion)
        assertNull(resp.error)
    }

    @Test
    fun `empty response decodes to empty state`() {
        val resp = decode("{}")
        assertEquals(0, resp.plugins.size)
        assertFalse(resp.bun)
        assertNull(resp.bunVersion)
    }

    @Test
    fun `title prefers ownName then spec`() {
        val resp = decode(
            """
            {"plugins":[
              {"spec":"npm:a","ownName":"Alpha"},
              {"spec":"npm:b","ownName":"   "},
              {"spec":"npm:c"}
            ]}
            """.trimIndent()
        )
        assertEquals("Alpha", resp.plugins[0].title)
        // 空白 ownName 视为无 → 回退 spec
        assertEquals("npm:b", resp.plugins[1].title)
        assertEquals("npm:c", resp.plugins[2].title)
    }

    @Test
    fun `unknown fields ignored and load error surfaced`() {
        val resp = decode(
            """
            {"plugins":[
              {"spec":"npm:x","error":"failed to load: missing entry","futureField":[1,2,3]}
            ],"newTopLevel":true}
            """.trimIndent()
        )
        val e = resp.plugins.single()
        assertEquals("npm:x", e.spec)
        assertEquals("failed to load: missing entry", e.error)
    }

    @Test
    fun `top level error decodes`() {
        val resp = decode("""{"plugins":[],"bun":false,"error":"bun not installed"}""")
        assertEquals("bun not installed", resp.error)
    }
}
