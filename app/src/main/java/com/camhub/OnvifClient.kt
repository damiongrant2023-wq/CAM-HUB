package com.camhub

import android.util.Xml
import java.io.StringReader
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.time.Instant
import java.util.Base64
import java.util.UUID
import org.xmlpull.v1.XmlPullParser

class OnvifAuthenticationException : Exception("Camera requires ONVIF username and password.")

class OnvifClient {
    fun getStreamUri(deviceServiceUrl: String, username: String, password: String): String {
        val deviceUrl = URL(deviceServiceUrl)
        require(deviceUrl.protocol == "http" || deviceUrl.protocol == "https") {
            "Camera returned an unsupported ONVIF service address."
        }
        val capabilities = request(
            deviceServiceUrl,
            "http://www.onvif.org/ver10/device/wsdl/GetCapabilities",
            """
                <tds:GetCapabilities>
                  <tds:Category>Media</tds:Category>
                </tds:GetCapabilities>
            """.trimIndent(),
            username,
            password
        )
        val mediaServiceUrl = findTextInElement(capabilities, "Media", "XAddr")
            ?: throw IllegalStateException("Camera did not provide an ONVIF media service address.")
        val mediaUrl = URL(mediaServiceUrl)
        require(
            (mediaUrl.protocol == "http" || mediaUrl.protocol == "https") &&
                mediaUrl.host.equals(deviceUrl.host, ignoreCase = true)
        ) {
            "Camera returned an ONVIF media address on a different host."
        }

        val profiles = request(
            mediaServiceUrl,
            "http://www.onvif.org/ver10/media/wsdl/GetProfiles",
            "<trt:GetProfiles/>",
            username,
            password
        )
        val profileToken = findProfileToken(profiles)
            ?: throw IllegalStateException("Camera did not provide an ONVIF media profile.")

        val streamResponse = request(
            mediaServiceUrl,
            "http://www.onvif.org/ver10/media/wsdl/GetStreamUri",
            """
                <trt:GetStreamUri>
                  <trt:StreamSetup>
                    <tt:Stream>RTP-Unicast</tt:Stream>
                    <tt:Transport><tt:Protocol>RTSP</tt:Protocol></tt:Transport>
                  </trt:StreamSetup>
                  <trt:ProfileToken>${escapeXml(profileToken)}</trt:ProfileToken>
                </trt:GetStreamUri>
            """.trimIndent(),
            username,
            password
        )
        val streamUri = findText(streamResponse, "Uri")
            ?: throw IllegalStateException("Camera did not return an RTSP stream address.")
        require(streamUri.startsWith("rtsp://", ignoreCase = true)) {
            "Camera returned an unsupported stream address."
        }
        return streamUri
    }

    private fun request(
        endpoint: String,
        action: String,
        body: String,
        username: String,
        password: String
    ): String {
        val securityHeader = if (username.isNotBlank()) {
            usernameToken(username, password)
        } else {
            ""
        }
        val envelope = """
            <?xml version="1.0" encoding="UTF-8"?>
            <s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"
              xmlns:tds="http://www.onvif.org/ver10/device/wsdl"
              xmlns:trt="http://www.onvif.org/ver10/media/wsdl"
              xmlns:tt="http://www.onvif.org/ver10/schema"
              xmlns:wsse="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-secext-1.0.xsd"
              xmlns:wsu="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity-utility-1.0.xsd">
              <s:Header>$securityHeader</s:Header>
              <s:Body>$body</s:Body>
            </s:Envelope>
        """.trimIndent()

        var result = post(endpoint, action, envelope)
        if (result.code == HttpURLConnection.HTTP_UNAUTHORIZED && username.isNotBlank()) {
            val challenge = result.authenticateHeader
                ?.takeIf { it.startsWith("Digest ", ignoreCase = true) }
                ?.let(::parseDigestChallenge)
            if (challenge != null) {
                val authorization = digestAuthorization(endpoint, username, password, challenge)
                result = post(endpoint, action, envelope, authorization)
            }
        }

        if (result.code == HttpURLConnection.HTTP_UNAUTHORIZED || result.body.contains("NotAuthorized")) {
            if (username.isNotBlank()) {
                throw IllegalStateException("Camera rejected the supplied ONVIF credentials.")
            }
            throw OnvifAuthenticationException()
        }
        if (result.code !in 200..299) {
            throw IllegalStateException("Camera ONVIF request failed (HTTP ${result.code}).")
        }
        return result.body
    }

    private data class SoapResponse(
        val code: Int,
        val body: String,
        val authenticateHeader: String?
    )

    private fun post(
        endpoint: String,
        action: String,
        envelope: String,
        authorization: String? = null
    ): SoapResponse {
        val connection = (URL(endpoint).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 5000
            readTimeout = 7000
            instanceFollowRedirects = false
            doOutput = true
            setRequestProperty("Content-Type", "application/soap+xml; charset=utf-8; action=\"$action\"")
            if (authorization != null) setRequestProperty("Authorization", authorization)
        }
        try {
            connection.outputStream.use { it.write(envelope.toByteArray(Charsets.UTF_8)) }
            val code = connection.responseCode
            val body = (if (code in 200..299) connection.inputStream else connection.errorStream)
                ?.bufferedReader(Charsets.UTF_8)
                ?.use { it.readText() }
                .orEmpty()
            return SoapResponse(code, body, connection.getHeaderField("WWW-Authenticate"))
        } finally {
            connection.disconnect()
        }
    }

    private fun parseDigestChallenge(header: String): Map<String, String> =
        Regex("""(\w+)\s*=\s*(?:"([^"]*)"|([^,\s]+))""")
            .findAll(header.removePrefix("Digest "))
            .associate { match ->
                match.groupValues[1].lowercase() to
                    (match.groupValues[2].ifEmpty { match.groupValues[3] })
            }

    private fun digestAuthorization(
        endpoint: String,
        username: String,
        password: String,
        challenge: Map<String, String>
    ): String {
        val realm = challenge["realm"] ?: throw IllegalStateException("Invalid camera authentication challenge.")
        val nonce = challenge["nonce"] ?: throw IllegalStateException("Invalid camera authentication challenge.")
        val advertisedQop = challenge["qop"]
            ?.split(',')
            ?.map(String::trim)
        val qop = advertisedQop?.firstOrNull { it.equals("auth", ignoreCase = true) }
        require(advertisedQop == null || qop != null) {
            "Camera uses an unsupported HTTP authentication quality of protection."
        }
        val algorithm = challenge["algorithm"]?.uppercase() ?: "MD5"
        require(algorithm == "MD5" || algorithm == "MD5-SESS") {
            "Camera uses an unsupported HTTP authentication algorithm."
        }
        val requestUri = URL(endpoint).let { url ->
            url.file.ifEmpty { "/" }
        }
        val cnonce = UUID.randomUUID().toString().replace("-", "")
        val nonceCount = "00000001"
        val ha1 = md5("$username:$realm:$password")
        val sessionHa1 = if (algorithm == "MD5-SESS") md5("$ha1:$nonce:$cnonce") else ha1
        val ha2 = md5("POST:$requestUri")
        val response = if (qop != null) {
            md5("$sessionHa1:$nonce:$nonceCount:$cnonce:$qop:$ha2")
        } else {
            md5("$sessionHa1:$nonce:$ha2")
        }

        return buildString {
            append("Digest username=\"${escapeHeader(username)}\", ")
            append("realm=\"${escapeHeader(realm)}\", ")
            append("nonce=\"${escapeHeader(nonce)}\", ")
            append("uri=\"${escapeHeader(requestUri)}\", ")
            append("response=\"$response\", algorithm=$algorithm")
            challenge["opaque"]?.let { append(", opaque=\"${escapeHeader(it)}\"") }
            if (qop != null) {
                append(", qop=$qop, nc=$nonceCount, cnonce=\"$cnonce\"")
            }
        }
    }

    private fun md5(value: String): String =
        MessageDigest.getInstance("MD5")
            .digest(value.toByteArray(Charsets.ISO_8859_1))
            .joinToString("") { "%02x".format(it) }

    private fun escapeHeader(value: String): String =
        value.replace("\\", "\\\\").replace("\"", "\\\"")

    private fun usernameToken(username: String, password: String): String {
        val nonce = ByteArray(20).also { java.security.SecureRandom().nextBytes(it) }
        val created = Instant.now().toString()
        val digestInput = nonce + created.toByteArray(Charsets.UTF_8) + password.toByteArray(Charsets.UTF_8)
        val passwordDigest = Base64.getEncoder().encodeToString(
            MessageDigest.getInstance("SHA-1").digest(digestInput)
        )
        val encodedNonce = Base64.getEncoder().encodeToString(nonce)
        val tokenId = "UsernameToken-${UUID.randomUUID()}"
        return """
            <wsse:Security s:mustUnderstand="1">
              <wsse:UsernameToken wsu:Id="$tokenId">
                <wsse:Username>${escapeXml(username)}</wsse:Username>
                <wsse:Password Type="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0#PasswordDigest">$passwordDigest</wsse:Password>
                <wsse:Nonce EncodingType="http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0#Base64Binary">$encodedNonce</wsse:Nonce>
                <wsu:Created>$created</wsu:Created>
              </wsse:UsernameToken>
            </wsse:Security>
        """.trimIndent()
    }

    private fun findTextInElement(xml: String, parentName: String, childName: String): String? {
        val parser = parser(xml)
        var targetDepth = -1
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG) {
                val name = parser.name.substringAfter(':')
                if (name.equals(parentName, ignoreCase = true)) targetDepth = parser.depth
                if (name.equals(childName, ignoreCase = true) && targetDepth >= 0) {
                    return parser.nextText().trim().takeIf(String::isNotEmpty)
                }
            } else if (parser.eventType == XmlPullParser.END_TAG &&
                parser.depth == targetDepth &&
                parser.name.substringAfter(':').equals(parentName, ignoreCase = true)
            ) {
                targetDepth = -1
            }
            parser.next()
        }
        return null
    }

    private fun findProfileToken(xml: String): String? {
        val parser = parser(xml)
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG &&
                parser.name.substringAfter(':').equals("Profiles", ignoreCase = true)
            ) {
                for (index in 0 until parser.attributeCount) {
                    if (parser.getAttributeName(index).substringAfter(':').equals("token", ignoreCase = true)) {
                        return parser.getAttributeValue(index)
                    }
                }
            }
            parser.next()
        }
        return null
    }

    private fun findText(xml: String, elementName: String): String? {
        val parser = parser(xml)
        while (parser.eventType != XmlPullParser.END_DOCUMENT) {
            if (parser.eventType == XmlPullParser.START_TAG &&
                parser.name.substringAfter(':').equals(elementName, ignoreCase = true)
            ) {
                return parser.nextText().trim().takeIf(String::isNotEmpty)
            }
            parser.next()
        }
        return null
    }

    private fun parser(xml: String): XmlPullParser =
        Xml.newPullParser().apply {
            setFeature(XmlPullParser.FEATURE_PROCESS_NAMESPACES, true)
            setInput(StringReader(xml))
        }

    private fun escapeXml(value: String): String = value
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")
}
