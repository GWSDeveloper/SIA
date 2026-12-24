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
    fun `English torch commands route instantly`() {
        val casesOn = listOf("open torch", "turn on torch", "torch on", "turn on flashlight", "flashlight on", "enable flashlight")
        for (input in casesOn) {
            val call = FastCommandRouter.tryRouteWithLabels(input, apps)
            assertNotNull("Expected fast route for: $input", call)
            assertEquals("toggle_torch", call!!.toolName)
            assertEquals("on", call.toolParams["state"])
        }

        val casesOff = listOf("turn off torch", "torch off", "turn off flashlight", "flashlight off", "disable torch")
        for (input in casesOff) {
            val call = FastCommandRouter.tryRouteWithLabels(input, apps)
            assertNotNull("Expected fast route for: $input", call)
            assertEquals("toggle_torch", call!!.toolName)
            assertEquals("off", call.toolParams["state"])
        }
    }

    @Test
    fun `connectivity commands route instantly in English`() {
        assertEquals("toggle_wifi", FastCommandRouter.tryRouteWithLabels("open wifi", apps)?.toolName)
        assertEquals("on", FastCommandRouter.tryRouteWithLabels("turn on wifi", apps)?.toolParams?.get("state"))
        assertEquals("off", FastCommandRouter.tryRouteWithLabels("turn off wifi", apps)?.toolParams?.get("state"))

        assertEquals("toggle_mobile_data", FastCommandRouter.tryRouteWithLabels("open data", apps)?.toolName)
        assertEquals("on", FastCommandRouter.tryRouteWithLabels("turn on mobile data", apps)?.toolParams?.get("state"))
        assertEquals("off", FastCommandRouter.tryRouteWithLabels("turn off data", apps)?.toolParams?.get("state"))

        assertEquals("toggle_bluetooth", FastCommandRouter.tryRouteWithLabels("open bluetooth", apps)?.toolName)
        assertEquals("on", FastCommandRouter.tryRouteWithLabels("turn on bluetooth", apps)?.toolParams?.get("state"))
        assertEquals("off", FastCommandRouter.tryRouteWithLabels("turn off bluetooth", apps)?.toolParams?.get("state"))

        assertEquals("open_system_settings", FastCommandRouter.tryRouteWithLabels("open hotspot", apps)?.toolName)
    }

    @Test
    fun `camera, photo, selfie, volume, brightness, media, and open app route instantly`() {
        assertEquals("open_camera", FastCommandRouter.tryRouteWithLabels("open camera", apps)?.toolName)
        assertEquals("take_photo", FastCommandRouter.tryRouteWithLabels("take a photo", apps)?.toolName)
        assertEquals("take_photo", FastCommandRouter.tryRouteWithLabels("take a picture", apps)?.toolName)
        assertEquals("take_selfie", FastCommandRouter.tryRouteWithLabels("take a selfie", apps)?.toolName)
        assertEquals("take_selfie", FastCommandRouter.tryRouteWithLabels("open selfie camera", apps)?.toolName)

        assertEquals("65", FastCommandRouter.tryRouteWithLabels("set volume to 65", apps)?.toolParams?.get("level"))
        assertEquals("up", FastCommandRouter.tryRouteWithLabels("volume up", apps)?.toolParams?.get("direction"))
        assertEquals("down", FastCommandRouter.tryRouteWithLabels("lower volume", apps)?.toolParams?.get("direction"))
        assertEquals("0", FastCommandRouter.tryRouteWithLabels("mute", apps)?.toolParams?.get("level"))

        assertEquals("100", FastCommandRouter.tryRouteWithLabels("brightness full", apps)?.toolParams?.get("level"))
        assertEquals("up", FastCommandRouter.tryRouteWithLabels("increase brightness", apps)?.toolParams?.get("direction"))
        assertEquals("down", FastCommandRouter.tryRouteWithLabels("brightness down", apps)?.toolParams?.get("direction"))

        assertEquals("pause", FastCommandRouter.tryRouteWithLabels("pause music", apps)?.toolName)
        assertEquals("next", FastCommandRouter.tryRouteWithLabels("next song", apps)?.toolName)
        assertEquals("close_app", FastCommandRouter.tryRouteWithLabels("go home", apps)?.toolName)

        val yt = FastCommandRouter.tryRouteWithLabels("open YouTube", apps)
        assertEquals("open_app", yt?.toolName)
        assertEquals("YouTube", yt?.toolParams?.get("app_name"))
    }

    @Test
    fun `Hinglish, Hindi, compound, conversational, and question utterances go to LLM`() {
        // Non-English / Hinglish must NOT be consumed by the English fast path
        assertNull(FastCommandRouter.tryRouteWithLabels("torch chalu kar do", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("torch band kardo", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("youtube kholo", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("टॉर्च ऑन कर दो", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("लाइट जला दो", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("aaj mood off hai", apps))

        // Compound / ambiguous / question
        assertNull(FastCommandRouter.tryRouteWithLabels("turn on torch and open youtube", apps))
        assertNull(FastCommandRouter.tryRouteWithLabels("how do I turn on torch?", apps))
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
