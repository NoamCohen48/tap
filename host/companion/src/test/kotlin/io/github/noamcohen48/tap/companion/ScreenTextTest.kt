package io.github.noamcohen48.tap.companion

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ScreenTextTest {
    @Test
    fun keepsWhatTheAllowedAppShowsAndNoTypedValue() {
        val screen = ScreenText.of("app", """<?xml version="1.0"?><hierarchy rotation="0">
            <node package="app" resource-id="app:id/root" text="" visible-to-user="true">
              <node package="app" text="Send &amp; close" clickable="true" enabled="false" visible-to-user="true"/>
              <node package="app" resource-id="app:id/box" text="my secret" hint="Message" editable="true" focused="true"/>
              <node package="app" text="dots" password="true" resource-id="app:id/pin"/>
              <node package="app" visible-to-user="false"><node package="app" text="behind"/></node>
            </node>
            <node package="other" text="not allowed"/></hierarchy>""")
        val elements = screen.getJSONArray("elements")
        assertEquals(3, elements.length())
        assertEquals("Send & close", elements.getJSONObject(0).getString("text"))
        assertEquals(false, elements.getJSONObject(0).getBoolean("enabled"))
        assertEquals("Message", elements.getJSONObject(1).getString("hint"))
        for (kept in listOf("my secret", "dots", "behind", "not allowed")) assertFalse(kept, kept in screen.toString())
    }
}
