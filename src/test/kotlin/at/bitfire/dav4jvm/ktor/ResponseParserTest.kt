/*
 * Copyright © All Contributors. See LICENSE and AUTHORS in the root directory for details.
 *
 * This Source Code Form is subject to the terms of the Mozilla Public
 * License, v. 2.0. If a copy of the MPL was not distributed with this
 * file, You can obtain one at https://mozilla.org/MPL/2.0/.
 *
 * SPDX-License-Identifier: MPL-2.0
 */

package at.bitfire.dav4jvm.ktor

import at.bitfire.dav4jvm.XmlUtils
import at.bitfire.dav4jvm.property.webdav.DisplayName
import at.bitfire.dav4jvm.property.webdav.ResourceType
import at.bitfire.dav4jvm.property.webdav.WebDAV
import io.kotest.matchers.collections.shouldContain
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.io.StringReader

class ResponseParserTest {

    private val baseUrl = Url("http://www.example.com/container/")
    private val parser = ResponseParser(baseUrl)


    @Test
    fun `parseResponse relation=SELF`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(StringReader("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                "<multistatus xmlns=\"DAV:\">\n" +
                "<response>\n" +
                "  <href>http://www.example.com/container/</href>\n" +
                "  <propstat>\n" +
                "    <prop xmlns:R=\"http://ns.example.com/boxschema/\">\n" +
                "      <R:bigbox/>\n" +
                "      <R:author/>\n" +
                "      <creationdate/>\n" +
                "      <displayname/>\n" +
                "      <resourcetype/>\n" +
                "      <supportedlock/>\n" +
                "    </prop>\n" +
                "    <status>HTTP/1.1 200 OK</status>\n" +
                "  </propstat>\n" +
                "</response>"
        ))
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals(Url("http://www.example.com/container/"), item.response.href)
        assertEquals(Response.HrefRelation.SELF, item.relation)
    }

    @Test
    fun `parseResponse relation=MEMBER`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(StringReader("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                "<multistatus xmlns=\"DAV:\">\n" +
                "<response>\n" +
                "  <href>http://www.example.com/container/front.html</href>\n" +
                "  <propstat>\n" +
                "    <prop xmlns:R=\"http://ns.example.com/boxschema/\">\n" +
                "      <R:bigbox/>\n" +
                "      <creationdate/>\n" +
                "      <displayname/>\n" +
                "      <getcontentlength/>\n" +
                "      <getcontenttype/>\n" +
                "      <getetag/>\n" +
                "      <getlastmodified/>\n" +
                "      <resourcetype/>\n" +
                "      <supportedlock/>\n" +
                "    </prop>\n" +
                "    <status>HTTP/1.1 200 OK</status>\n" +
                "  </propstat>\n" +
                "</response>"
        ))
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals(Url("http://www.example.com/container/front.html"), item.response.href)
        assertEquals(Response.HrefRelation.MEMBER, item.relation)
    }

    @Test
    fun `parseResponse relation=OTHER`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(StringReader("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                "<multistatus xmlns=\"DAV:\">\n" +
                "<response>\n" +
                "  <href>http://other.example.com/was-not-requested</href>\n" +
                "  <propstat>\n" +
                "    <prop xmlns:R=\"http://ns.example.com/boxschema/\">\n" +
                "      <R:bigbox/>\n" +
                "      <creationdate/>\n" +
                "      <displayname/>\n" +
                "      <getcontentlength/>\n" +
                "      <getcontenttype/>\n" +
                "      <getetag/>\n" +
                "      <getlastmodified/>\n" +
                "      <resourcetype/>\n" +
                "      <supportedlock/>\n" +
                "    </prop>\n" +
                "    <status>HTTP/1.1 200 OK</status>\n" +
                "  </propstat>\n" +
                "</response>"
        ))
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals(Url("http://other.example.com/was-not-requested"), item.response.href)
        assertEquals(Response.HrefRelation.OTHER, item.relation)
    }

    @Test
    fun `parseResponse collection href gets trailing slash`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(
            StringReader(
                "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                        "<multistatus xmlns=\"DAV:\">\n" +
                        "<response>\n" +
                        "  <href>http://www.example.com/container</href>\n" +
                        "  <propstat>\n" +
                        "    <prop>\n" +
                        "      <resourcetype><collection/></resourcetype>\n" +
                        "    </prop>\n" +
                        "    <status>HTTP/1.1 200 OK</status>\n" +
                        "  </propstat>\n" +
                        "</response>"
            )
        )
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals(Url("http://www.example.com/container/"), item.response.href)
        assertEquals(Response.HrefRelation.SELF, item.relation)
    }

    @Test
    fun `parseResponse non-collection href unchanged`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(
            StringReader(
                "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                        "<multistatus xmlns=\"DAV:\">\n" +
                        "<response>\n" +
                        "  <href>http://www.example.com/container/file.txt</href>\n" +
                        "  <propstat>\n" +
                        "    <prop>\n" +
                        "      <resourcetype/>\n" +
                        "    </prop>\n" +
                        "    <status>HTTP/1.1 200 OK</status>\n" +
                        "  </propstat>\n" +
                        "</response>"
            )
        )
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals(Url("http://www.example.com/container/file.txt"), item.response.href)
    }

    @Test
    fun `parseResponse without href returns null`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(
            StringReader(
                "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                        "<multistatus xmlns=\"DAV:\">\n" +
                        "<response>\n" +
                        "  <propstat>\n" +
                        "    <prop><resourcetype/></prop>\n" +
                        "    <status>HTTP/1.1 200 OK</status>\n" +
                        "  </propstat>\n" +
                        "</response>"
            )
        )
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)

        assertNull(item)
    }

    @Test
    fun `parseResponse multiple propstats`() {
        val xml = XmlUtils.newPullParser()
        xml.setInput(
            StringReader(
                "<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                        "<multistatus xmlns=\"DAV:\">\n" +
                        "<response>\n" +
                        "  <href>http://www.example.com/container/member.txt</href>\n" +
                        "  <propstat>\n" +
                        "    <prop><getetag>\"abc\"</getetag></prop>\n" +
                        "    <status>HTTP/1.1 200 OK</status>\n" +
                        "  </propstat>\n" +
                        "  <propstat>\n" +
                        "    <prop><displayname/></prop>\n" +
                        "    <status>HTTP/1.1 404 Not Found</status>\n" +
                        "  </propstat>\n" +
                        "</response>"
            )
        )
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals(2, item.response.propstat.size)
    }


    @Test
    fun `parseResponse maps response status`() {
        val response = parse("<response><href>/container/</href><status>HTTP/1.1 403 Forbidden</status></response>")

        response.status shouldBe HttpStatusCode.Forbidden
    }

    @Test
    fun `parseResponse maps invalid response status to 500`() {
        val response = parse("<response><href>/container/</href><status>Invalid Status Line</status></response>")

        response.status shouldBe HttpStatusCode.InternalServerError
    }

    @Test
    fun `parseResponse ignores properties of propstat with invalid status`() {
        val response = parse(
            """
            <response>
              <href>/container/</href>
              <propstat>
                <prop><resourcetype><collection/></resourcetype></prop>
                <status>Invalid Status Line</status>
              </propstat>
            </response>
        """
        )

        response[ResourceType::class.java].shouldBeNull()
    }

    @Test
    fun `parseResponse assumes 200 OK for propstat without status`() {
        val response = parse(
            """
            <response>
              <href>/container/</href>
              <propstat><prop><displayname>Without Status</displayname></prop></propstat>
            </response>
        """
        )

        response.propstat.single().status shouldBe HttpStatusCode.OK
        response[DisplayName::class.java]?.displayName shouldBe "Without Status"
    }

    @Test
    fun `parseResponse prefers property of 200 OK propstat`() {
        val response = parse(
            """
            <response>
              <href>/container/</href>
              <propstat>
                <prop><resourcetype><collection/></resourcetype></prop>
                <status>HTTP/1.1 200 OK</status>
              </propstat>
              <propstat>
                <prop><resourcetype/></prop>
                <status>HTTP/1.1 404 Not Found</status>
              </propstat>
            </response>
        """
        )

        response[ResourceType::class.java].shouldNotBeNull().types shouldContain WebDAV.Collection
    }

    private fun parse(responseXml: String): Response {
        val xml = XmlUtils.newPullParser()
        xml.setInput(StringReader("<multistatus xmlns='DAV:'>$responseXml</multistatus>"))
        xml.nextTag()   // multistatus
        xml.nextTag()   // response
        return (parser.parseResponse(xml) as MultiStatusItem.Response).response
    }


    @Test
    fun `resolveHref with absolute URL`() {
        assertEquals(
            Url("http://www.example.com/container/member"),
            parser.resolveHref("http://www.example.com/container/member")
        )
    }

    @Test
    fun `resolveHref with absolute path`() {
        assertEquals(
            Url("http://www.example.com/container/member"),
            parser.resolveHref("/container/member")
        )
    }

    @Test
    fun `resolveHref with relative path`() {
        assertEquals(
            Url("http://www.example.com/container/member"),
            parser.resolveHref("member")
        )
    }

    @Test
    fun `resolveHref with relative path with colon`() {
        assertEquals(
            Url("http://www.example.com/container/mem:ber"),
            parser.resolveHref("mem:ber")
        )
    }

    @Test
    fun `resolveHref keeps percent-encoding`() {
        /* Some servers (e.g. Stalwart) only accept report hrefs in exactly the form they
           returned them and would reply 404 otherwise, see RFC 4918 6.4 (hrefs must be
           treated as opaque). */
        val resolved = parser.resolveHref("/container/user%40example.com/event%40name.ics")

        assertEquals("/container/user%40example.com/event%40name.ics", resolved?.encodedPath)
    }

    @Test
    fun `parseResponse member with differently encoded href`() {
        /* location with literal "@", but server href (absolute path) with "%40" */
        val parser = ResponseParser(Url("http://www.example.com/dav/user@example.com/"))
        val xml = XmlUtils.newPullParser()
        xml.setInput(StringReader("<?xml version=\"1.0\" encoding=\"utf-8\" ?>\n" +
                "<multistatus xmlns=\"DAV:\">\n" +
                "<response>\n" +
                "  <href>/dav/user%40example.com/event.ics</href>\n" +
                "  <propstat>\n" +
                "    <prop><getetag>\"abc\"</getetag></prop>\n" +
                "    <status>HTTP/1.1 200 OK</status>\n" +
                "  </propstat>\n" +
                "</response>"
        ))
        xml.nextTag()   // multistatus
        xml.nextTag()   // response

        val item = parser.parseResponse(xml)
        item as MultiStatusItem.Response

        assertEquals("/dav/user%40example.com/event.ics", item.response.href.encodedPath)
        assertEquals(Response.HrefRelation.MEMBER, item.relation)
    }

}
