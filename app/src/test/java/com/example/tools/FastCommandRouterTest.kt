package com.example.tools

import com.example.provider.ToolCallParser
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class FastCommandRouterTest {

    private val apps = listOf("YouTube", "WhatsApp", "Instagram", "Spotify", "Chrome")

    @Test
    fun `torch commands route instantly in English, Hinglish, and Hindi`() {
        val casesOn = listOf(
            "torch on",
            "torch chalu kar do",
            "torch jala do",
            "flashlight enable please",
            "टॉर्च ऑन कर दो",
            "लाइट जला दो"
        )
        for (input in casesOn) {
            val call = FastCommandRouter.tryRouteWithLabels(input, apps)
            assertNotNull("Expected fast route for: $input", call)
            assertEquals("toggle_torch", call!!.toolName)
            assertEquals("on", call.toolParams["state"])
        }

        val casesOff = listOf("torch off", "torch band kardo", "flashlight off", "टॉर्च बंद करो")
        for (input in casesOff) {
            val call = FastCommandRouter.tryRouteWithLabels(input, apps)
            assertNotNull("Expected fast route for: $input", call)
            assertEquals("toggle_torch", call!!.toolName)
            assertEquals("off", call.toolParams["state"])
        }
    }

    @Test
    fun `volume, brightness, media, and exact app launches route instantly`() {
        val vol = FastCommandRouter.tryRouteWithLabels("volume 65 percent", apps)
        assertEquals("set_volume", vol?.toolName)
        assertEquals("65", vol?.toolParams?.get("level"))

        val mute = FastCommandRouter.tryRouteWithLabels("awaz mute kardo", apps)
        assertEquals("set_volume", mute?.toolName)
        assertEquals("0", mute?.toolParams?.get("level"))

        val bright = FastCommandRouter.tryRouteWithLabels("brightness full", apps)
        assertEquals("set_brightness", bright?.toolName)
        assertEquals("100", bright?.toolParams?.get("level"))

        assertEquals("pause", FastCommandRouter.tryRouteWithLabels("pause music", apps)?.toolName)
        assertEquals("next", FastCommandRouter.tryRouteWithLabels("agla gaana", apps)?.toolName)
        assertEquals("open_camera", FastCommandRouter.tryRouteWithLabels("camera kholo", apps)?.toolName)

        val yt = FastCommandRouter.tryRouteWithLabels("YouTube kholo", apps)
        assertEquals("open_app", yt?.toolName)
        assertEquals("YouTube", yt?.toolParams?.get("app_name"))
    }

    @Test
    fun `compound, conversational, ambiguous, and question utterances go to LLM`() {
        assertNull(FastCommandRouter.tryRouteWithLabels("torch on karo aur youtube kholo", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("aaj mood off hai", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("open kardo", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("torch kaise on hoti hai?", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("open unknownappxyz", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("who won today's match?", apps))
    }

    @Test
    fun `forgiving ToolCallParser handles flat tool object, aliases, and trailing comma`() {
        val flat = ToolCallParser.parse("""```TOOL_CALLS
[{"tool":"toggle_torch","state":"on",},]
```""")
        assertEquals(1, flat.toolCalls.size)
        assertEquals("toggle_torch", flat.toolCalls[0].toolName)
        assertEquals("on", flat.toolCalls[0].toolParams["state"])

        val alias = ToolCallParser.parse("""{"name":"open_app","parameters":{"app_name":"WhatsApp"}}""")
        assertEquals(1, alias.toolCalls.size)
        assertEquals("open_app", alias.toolCalls[0].toolName)
        assertEquals("WhatsApp", alias.toolCalls[0].toolParams["app_name"])

        val ordinary = ToolCallParser.parse("""{"name":"Rahul","role":"friend"}""")
        assertTrue(ordinary.toolCalls.isEmpty())
    }
}
