package com.guardeye.app.webrtc

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class TurnCredentialsProviderTest {

    @Test
    fun parseIceServersJson_parsesCloudflareTurnResponse() {
        val json = """
            {
              "iceServers": [
                {
                  "urls": [
                    "stun:stun.cloudflare.com:3478",
                    "turn:turn.cloudflare.com:3478?transport=udp",
                    "turn:turn.cloudflare.com:3478?transport=tcp",
                    "turns:turn.cloudflare.com:5349?transport=tcp"
                  ],
                  "username": "cf-user",
                  "credential": "cf-pass"
                }
              ]
            }
        """.trimIndent()

        val servers = TurnCredentialsProvider.parseIceServersJson(json)
        assertEquals(1, servers.size)
        assertEquals(4, servers[0].urls.size)
        assertEquals("cf-user", servers[0].username)
        assertEquals("cf-pass", servers[0].password)
    }

    @Test
    fun parseIceServersJson_handlesMissingOrInvalidInput() {
        assertTrue(TurnCredentialsProvider.parseIceServersJson(null).isEmpty())
        assertTrue(TurnCredentialsProvider.parseIceServersJson("{}").isEmpty())
        assertTrue(TurnCredentialsProvider.parseIceServersJson("not-json").isEmpty())
    }
}
