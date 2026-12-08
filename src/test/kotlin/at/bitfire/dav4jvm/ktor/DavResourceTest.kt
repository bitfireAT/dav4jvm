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

import at.bitfire.dav4jvm.Property
import at.bitfire.dav4jvm.ktor.Response.HrefRelation
import at.bitfire.dav4jvm.ktor.exception.DavException
import at.bitfire.dav4jvm.ktor.exception.HttpException
import at.bitfire.dav4jvm.property.caldav.CalDAV
import at.bitfire.dav4jvm.property.carddav.CardDAV
import at.bitfire.dav4jvm.property.webdav.DisplayName
import at.bitfire.dav4jvm.property.webdav.ResourceType
import at.bitfire.dav4jvm.property.webdav.WebDAV
import io.kotest.assertions.ktor.client.shouldHaveContentType
import io.kotest.assertions.ktor.client.shouldHaveStatus
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.assertions.throwables.shouldThrowWithMessage
import io.kotest.core.spec.style.FunSpec
import io.kotest.datatest.withContexts
import io.kotest.datatest.withTests
import io.kotest.engine.names.WithDataTestName
import io.kotest.inspectors.forAll
import io.kotest.matchers.booleans.shouldBeTrue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.collections.shouldBeSingle
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.string.shouldContain
import io.kotest.matchers.types.shouldBeInstanceOf
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.request.prepareGet
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.toList

private val sampleUrl = Url("https://127.0.0.1/dav/")
private val sampleDestination = sampleUrl.resolve("test")!!

private val xmlHeaders = headersOf(HttpHeaders.ContentType, DavResource.MIME_XML_UTF8.toString())
private const val emptyMultiStatus = "<multistatus xmlns='DAV:'/>"

/** Request-sending method of [DavResource] with the cross-cutting rules that apply to it. */
private class Op(
    val name: String,
    val verb: String,
    /** success response is 207 Multi-Status with XML body */
    val multiStatusResponse: Boolean = false,
    /** 207 Multi-Status means that a member failed */
    val multiStatusIsError: Boolean = false,
    /** other 2xx than 207 Multi-Status is accepted as success */
    val acceptsOtherSuccess: Boolean = false,
    val acceptsXml: Boolean = multiStatusResponse,
    /** sends `TextContent("body", text/plain)` */
    val sendsTextBody: Boolean = false,
    /** sets [DavResource.location] itself (instead of keeping the redirect target) */
    val setsLocation: Boolean = false,
    /** passes `additionalHeaders` on to the method */
    val sendsAdditionalHeaders: Boolean = false,
    /** for methods that don't follow redirects by default */
    val requestFollowingRedirects: (suspend DavResource.() -> Unit)? = null,
    val request: suspend DavResource.(additionalHeaders: Headers) -> Unit
) : WithDataTestName {
    override fun dataTestName() = name

    suspend fun call(dav: DavResource, additionalHeaders: Headers = Headers.Empty) = dav.request(additionalHeaders)

    suspend fun callFollowingRedirects(dav: DavResource) =
        if (requestFollowingRedirects != null) dav.requestFollowingRedirects() else call(dav)
}

private val ops = listOf(
    Op("options()", "OPTIONS", requestFollowingRedirects = { options(followRedirects = true) }) { options() },
    Op("move()", "MOVE", multiStatusIsError = true, setsLocation = true) { move(sampleDestination, true) {} },
    Op("copy()", "COPY", multiStatusIsError = true) { copy(sampleDestination, true) {} },
    Op("mkCol()", "MKCOL", multiStatusIsError = true, acceptsXml = true, sendsAdditionalHeaders = true) {
        mkCol(null, additionalHeaders = it) {}
    },
    Op("head()", "HEAD") { head {} },
    Op("get()", "GET", sendsAdditionalHeaders = true) { get(it) {} },
    Op("getRange()", "GET", sendsAdditionalHeaders = true) { getRange(0, 1, it) {} },
    Op("post()", "POST", sendsTextBody = true, sendsAdditionalHeaders = true) {
        post(TextContent("body", ContentType.Text.Plain), it) {}
    },
    Op("put()", "PUT", sendsTextBody = true, sendsAdditionalHeaders = true) {
        put(TextContent("body", ContentType.Text.Plain), it) {}
    },
    Op("delete()", "DELETE", multiStatusIsError = true, sendsAdditionalHeaders = true) { delete(it) {} },
    Op("propfind()", "PROPFIND", multiStatusResponse = true) { propfind(0, WebDAV.ResourceType).toList() },
    Op("proppatch()", "PROPPATCH", multiStatusResponse = true, acceptsOtherSuccess = true) {
        proppatch(emptyMap(), emptyList()).toList()
    },
    Op("search()", "SEARCH", multiStatusResponse = true) { search("<search/>").toList() }
)

/** Method of [DavResource] with variable `overwrite` */
private data class OverwritingOp(
    val name: String,
    val request: suspend DavResource.(overwrite: Boolean) -> Unit
) : WithDataTestName {
    override fun dataTestName() = name
}

private val overwritingOps = listOf(
    OverwritingOp("move()") { move(sampleDestination, it) {} },
    OverwritingOp("copy()") { copy(sampleDestination, it) {} }
)

/** `Overwrite` header that move() and copy() send for given `overwrite` */
private data class OverwriteHeader(val overwrite: Boolean, val header: String?) : WithDataTestName {
    override fun dataTestName() = "overwrite=$overwrite sends Overwrite: $header"
}

/** `Depth` header that propfind() sends for given `depth` */
private data class DepthHeader(val depth: Int, val header: String) : WithDataTestName {
    override fun dataTestName() = "depth=$depth sends Depth: $header"
}

/** 207 Multi-Status response that [DavResource.assertMultiStatus] accepts */
private data class MultiStatusResponse(
    val name: String,
    val contentType: ContentType?,
    val body: String = ""
) : WithDataTestName {
    override fun dataTestName() = "accepts $name"
}

class DavResourceTest : FunSpec({

    // rules that apply to all (or a group of) request methods

    context("sends request method to resource location") {
        withTests(ops) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            with(engine.requestHistory.shouldBeSingle()) {
                method.value shouldBe op.verb
                url.encodedPath shouldBe "/dav/"
            }
        }
    }

    context("accepts XML") {
        withTests(ops.filter { it.acceptsXml }) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            engine.requestHistory.shouldBeSingle().headers.getAll(HttpHeaders.Accept) shouldBe
                    listOf("application/xml", "text/xml")
        }
    }

    context("sends Destination and Overwrite header") {
        withContexts(overwritingOps) { (_, request) ->
            withTests(
                OverwriteHeader(overwrite = false, header = "F"),
                OverwriteHeader(overwrite = true, header = null)
            ) { (overwrite, header) ->
                val engine = statusEngine(HttpStatusCode.Created)

                davResource(engine).request(overwrite)

                with(engine.requestHistory.shouldBeSingle()) {
                    headers[HttpHeaders.Destination] shouldBe sampleDestination.toString()
                    headers[HttpHeaders.Overwrite] shouldBe header
                }
            }
        }
    }

    context("sends additional headers, also after redirect") {
        withTests(ops.filter { it.sendsAdditionalHeaders }) { op ->
            val engine = redirectEngine(op)

            op.call(davResource(engine), headersOf(HttpHeaders.IfMatch, "\"ETag\""))

            engine.requestHistory.forAll { it.headers[HttpHeaders.IfMatch] shouldBe "\"ETag\"" }
        }
    }

    context("sends XML body") {
        withTests(ops.filter { it.multiStatusResponse }) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            engine.requestHistory.shouldBeSingle().body.contentType shouldBe DavResource.MIME_XML_UTF8
        }
    }

    context("sends request body") {
        withTests(ops.filter { it.sendsTextBody }) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            with(engine.requestHistory.shouldBeSingle().body.shouldBeInstanceOf<TextContent>()) {
                contentType shouldBe ContentType.Text.Plain
                text shouldBe "body"
            }
        }
    }

    context("follows redirect with same method") {
        withTests(ops) { op ->
            val engine = redirectEngine(op)

            op.callFollowingRedirects(davResource(engine))

            engine.requestHistory.map { it.url.encodedPath } shouldBe listOf("/dav/", "/target/")
            engine.requestHistory.forAll { it.method.value shouldBe op.verb }
        }
    }

    context("updates location after redirect") {
        withTests(ops.filter { !it.setsLocation }) { op ->
            val dav = davResource(redirectEngine(op))

            op.callFollowingRedirects(dav)

            dav.location shouldBe sampleUrl.resolve("/target/")
        }
    }

    context("HTTP error status throws HttpException") {
        withTests(ops) { op ->
            val dav = davResource(statusEngine(HttpStatusCode.InternalServerError))

            shouldThrow<HttpException> { op.call(dav) }.statusCode shouldBe 500
        }
    }

    context("207 Multi-Status throws HttpException") {
        withTests(ops.filter { it.multiStatusIsError }) { op ->
            val dav = davResource(statusEngine(HttpStatusCode.MultiStatus))

            shouldThrow<HttpException> { op.call(dav) }.statusCode shouldBe 207
        }
    }

    context("non-207 success status throws DavException") {
        withTests(ops.filter { it.multiStatusResponse && !it.acceptsOtherSuccess }) { op ->
            val dav = davResource(statusEngine())

            shouldThrowWithMessage<DavException>("Expected 207 Multi-Status, got 200 OK") { op.call(dav) }
        }
    }


    // method-specific behavior (in order of DavResource)

    context("options()") {
        test("returns trimmed DAV capabilities") {
            val dav = davResource(statusEngine(HttpStatusCode.OK, headersOf("DAV", "  1,  2 ,3,hyperactive-access")))

            val (davCapabilities) = dav.options()

            davCapabilities shouldBe setOf("1", "2", "3", "hyperactive-access")
        }

        test("returns no capabilities without DAV header") {
            val dav = davResource(statusEngine())

            val (davCapabilities) = dav.options()

            davCapabilities.shouldBeEmpty()
        }

        test("sends Content-Length: 0 and disables compression") {
            val engine = statusEngine()

            davResource(engine).options()

            with(engine.requestHistory.shouldBeSingle()) {
                headers[HttpHeaders.ContentLength] shouldBe "0"
                headers[HttpHeaders.AcceptEncoding] shouldBe "identity"
            }
        }

        test("doesn't follow redirects by default") {
            val dav = davResource(MockEngine { respondRedirect(HttpStatusCode.Found, "/target/") })

            shouldThrow<HttpException> { dav.options() }.statusCode shouldBe 302
        }
    }

    context("move()") {
        test("returns callback result and updates location to destination") {
            val dav = davResource(statusEngine(HttpStatusCode.NoContent))

            val result = dav.move(sampleDestination, true) { "result" }

            result shouldBe "result"
            dav.location shouldBe sampleDestination
        }

        test("updates location from Location header") {
            val dav = davResource(statusEngine(HttpStatusCode.Created, headersOf(HttpHeaders.Location, "/moved/")))

            dav.move(sampleDestination, true) {}

            dav.location shouldBe sampleUrl.resolve("/moved/")
        }
    }

    context("copy()") {
        test("returns callback result and keeps location") {
            val dav = davResource(statusEngine(HttpStatusCode.Created))

            val result = dav.copy(sampleDestination, false) { "result" }

            result shouldBe "result"
            dav.location shouldBe sampleUrl
        }
    }

    context("mkCol()") {
        test("sends XML body") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).mkCol("<mkcol/>") {}

            with(engine.requestHistory.shouldBeSingle()) {
                body.contentType shouldBe DavResource.MIME_XML_UTF8
                body.shouldBeInstanceOf<TextContent>().text shouldBe "<mkcol/>"
            }
        }

        test("without body sends no Content-Type") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).mkCol(null) {}

            engine.requestHistory.shouldBeSingle().headers[HttpHeaders.ContentType].shouldBeNull()
        }

        test("uses given method name") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).mkCol("<mkcalendar/>", methodName = "MKCALENDAR") {}

            engine.requestHistory.shouldBeSingle().method.value shouldBe "MKCALENDAR"
        }

        test("appends trailing slash to location") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine, Url("https://127.0.0.1/dav/new")).mkCol(null) {}

            engine.requestHistory.shouldBeSingle().url.encodedPath shouldBe "/dav/new/"
        }
    }

    context("get()") {
        test("passes response to callback and returns its result") {
            val dav = davResource(MockEngine {
                respond("content", HttpStatusCode.OK, headersOf(HttpHeaders.ContentType, "application/x-test-result"))
            })

            val result = dav.get { response ->
                response shouldHaveStatus 200
                response shouldHaveContentType ContentType.parse("application/x-test-result")
                response.bodyAsText() shouldBe "content"
                "result"
            }

            result shouldBe "result"
        }

        test("disables compression by default") {
            val engine = statusEngine()

            davResource(engine).get {}

            with(engine.requestHistory.shouldBeSingle()) {
                headers[HttpHeaders.Accept] shouldBe "*/*"
                headers[HttpHeaders.AcceptEncoding] shouldBe "identity"
            }
        }

        test("disableCompression=false sends no Accept-Encoding") {
            val engine = statusEngine()

            davResource(engine).get(disableCompression = false) {}

            engine.requestHistory.shouldBeSingle().headers[HttpHeaders.AcceptEncoding].shouldBeNull()
        }
    }

    context("getRange()") {
        test("sends Range header for offset and size") {
            val engine = statusEngine(HttpStatusCode.PartialContent)

            val result = davResource(engine).getRange(100, 342) { "result" }

            result shouldBe "result"
            engine.requestHistory.shouldBeSingle().headers[HttpHeaders.Range] shouldBe "bytes=100-441"
        }
    }

    context("propfind()") {
        withTests(
            DepthHeader(depth = 0, header = "0"),
            DepthHeader(depth = 1, header = "1"),
            DepthHeader(depth = -1, header = "infinity")
        ) { (depth, header) ->
            val engine = multiStatusEngine(emptyMultiStatus)

            davResource(engine).propfind(depth, WebDAV.ResourceType).toList()

            engine.requestHistory.shouldBeSingle().headers[HttpHeaders.Depth] shouldBe header
        }

        test("sends requested properties") {
            val engine = multiStatusEngine(emptyMultiStatus)

            davResource(engine).propfind(0, WebDAV.ResourceType, CalDAV.CalendarData, CardDAV.AddressData).toList()

            with(engine.requestHistory.shouldBeSingle().body.shouldBeInstanceOf<TextContent>().text) {
                this shouldContain "<propfind xmlns=\"DAV:\""
                this shouldContain "<resourcetype />"
                this shouldContain "<CAL:calendar-data />"
                this shouldContain "<CARD:address-data />"
            }
        }

        test("emits nothing without response elements") {
            val dav = davResource(multiStatusEngine(emptyMultiStatus))

            val items = dav.propfind(0, WebDAV.ResourceType).toList()

            items.shouldBeEmpty()
        }

        test("resolves hrefs and relations against location") {
            val collection = "<resourcetype><collection/></resourcetype>"
            fun response(href: String, prop: String) =
                "<response><href>$href</href>" +
                        "<propstat><prop>$prop</prop><status>HTTP/1.1 200 OK</status></propstat>" +
                        "</response>"

            val dav = davResource(
                multiStatusEngine(
                "<multistatus xmlns='DAV:'>" +
                        response("$sampleUrl", "$collection<displayname>My DAV Collection</displayname>") +
                        response("/dav/subcollection", "$collection<displayname>A Subfolder</displayname>") +
                        response("/dav/uid@host:file", "<displayname>Absolute path with @ and :</displayname>") +
                        response("relative-uid@host.file", "<displayname>Relative path with @</displayname>") +
                        response("relative:colon.vcf", "<displayname>Relative path with colon</displayname>") +
                        response("/something-very/else", "<displayname>Not requested</displayname>") +
                        "</multistatus>"
                )
            )

            val items = dav.propfind(1, WebDAV.ResourceType, WebDAV.DisplayName).responsesWithRelation().toList()

            items.map { (response, relation) ->
                Triple(response.href, relation, response[DisplayName::class.java]?.displayName)
            } shouldContainExactlyInAnyOrder listOf(
                Triple(sampleUrl.resolve("/dav/"), HrefRelation.SELF, "My DAV Collection"),
                Triple(sampleUrl.resolve("/dav/subcollection/"), HrefRelation.MEMBER, "A Subfolder"),
                Triple(sampleUrl.resolve("/dav/uid@host:file"), HrefRelation.MEMBER, "Absolute path with @ and :"),
                Triple(sampleUrl.resolve("/dav/relative-uid@host.file"), HrefRelation.MEMBER, "Relative path with @"),
                Triple(sampleUrl.resolve("/dav/relative:colon.vcf"), HrefRelation.MEMBER, "Relative path with colon"),
                Triple(sampleUrl.resolve("/something-very/else"), HrefRelation.OTHER, "Not requested")
            )
            items.forAll { (response, _) -> response.isSuccess().shouldBeTrue() }
            items.filter { (response, _) ->
                response[ResourceType::class.java]?.types?.contains(WebDAV.Collection) == true
            }.map { (response, _) -> response.href } shouldContainExactlyInAnyOrder listOf(
                sampleUrl.resolve("/dav/"),
                sampleUrl.resolve("/dav/subcollection/")
            )
        }

        test("malformed XML throws DavException") {
            val dav = davResource(multiStatusEngine("<malformed-xml>"))

            shouldThrow<DavException> { dav.propfind(0, WebDAV.ResourceType).toList() }
        }

        test("missing multistatus root element throws DavException") {
            val dav = davResource(multiStatusEngine("<test></test>"))

            shouldThrowWithMessage<DavException>("Multi-Status response didn't contain multistatus XML element") {
                dav.propfind(0, WebDAV.ResourceType).toList()
            }
        }
    }

    context("proppatch()") {
        test("createProppatchXml() builds set and remove elements") {
            val xml = DavResource.createProppatchXml(
                setProperties = mapOf(Property.Name("sample", "setThis") to "Some Value"),
                removeProperties = listOf(Property.Name("sample", "removeThis"))
            )

            xml shouldBe "<?xml version=\"1.0\" encoding=\"UTF-8\"?>" +
                    "<d:propertyupdate xmlns:d=\"DAV:\">" +
                    "<d:set><d:prop><n1:setThis xmlns:n1=\"sample\">Some Value</n1:setThis></d:prop></d:set>" +
                    "<d:remove><d:prop><n2:removeThis xmlns:n2=\"sample\" /></d:prop></d:remove>" +
                    "</d:propertyupdate>"
        }

        test("sends body built by createProppatchXml()") {
            val engine = multiStatusEngine(emptyMultiStatus)
            val setProperties = mapOf(Property.Name("sample", "setThis") to "Some Value")
            val removeProperties = listOf(Property.Name("sample", "removeThis"))

            davResource(engine).proppatch(setProperties, removeProperties).toList()

            engine.requestHistory.shouldBeSingle().body.shouldBeInstanceOf<TextContent>().text shouldBe
                    DavResource.createProppatchXml(setProperties, removeProperties)
        }

        test("204 No Content is successful") {
            val dav = davResource(statusEngine(HttpStatusCode.NoContent))

            val success = dav.proppatch(setProperties = emptyMap(), removeProperties = emptyList()).allSuccessful()

            success.shouldBeTrue()
        }

        test("204 No Content with Multi-Status body ignores the body") {
            val dav = davResource(MockEngine {
                respond(
                    """
                    <multistatus xmlns='DAV:'>
                      <response><href>/dav</href><status>HTTP/1.1 403 Forbidden</status></response>
                    </multistatus>
                    """,
                    HttpStatusCode.NoContent,
                    xmlHeaders
                )
            })

            val items = dav.proppatch(setProperties = emptyMap(), removeProperties = emptyList()).toList()

            items.shouldBeEmpty()
        }
    }

    context("search()") {
        test("sends search body and returns found responses") {
            val engine = multiStatusEngine(
                """
                <multistatus xmlns='DAV:'>
                  <response>
                    <href>/dav</href>
                    <propstat><prop><displayname>Found something</displayname></prop></propstat>
                  </response>
                </multistatus>
                """
            )

            val response = davResource(engine).search("<TEST/>").responses().toList().shouldBeSingle()

            response[DisplayName::class.java]?.displayName shouldBe "Found something"
            engine.requestHistory.shouldBeSingle().body.shouldBeInstanceOf<TextContent>().text shouldBe "<TEST/>"
        }
    }

    context("followRedirects()") {
        withTests(301, 302, 307, 308) { status ->
            val engine = MockEngine { request ->
                if (request.url.encodedPath == "/target/")
                    respond("", HttpStatusCode.NoContent)
                else
                    respondRedirect(HttpStatusCode.fromValue(status), "/target/")
            }

            val dav = followRedirects(engine)

            engine.requestHistory.map { it.url.encodedPath } shouldBe listOf("/dav/", "/target/")
            dav.location shouldBe sampleUrl.resolve("/target/")
        }

        test("rejects redirect from HTTPS to HTTP") {
            val engine = MockEngine { respondRedirect(HttpStatusCode.Found, "http://127.0.0.1/dav/") }

            shouldThrowWithMessage<DavException>("Received redirect from HTTPS to HTTP") { followRedirects(engine) }
        }

        test("rejects redirect without Location") {
            val engine = statusEngine(HttpStatusCode.Found)

            shouldThrowWithMessage<DavException>("Redirected without new Location") { followRedirects(engine) }
        }

        test("stops after ${DavResource.MAX_REDIRECTS} redirects") {
            val engine = MockEngine { respondRedirect(HttpStatusCode.Found, "/loop/") }

            shouldThrowWithMessage<DavException>("Too many redirects") { followRedirects(engine) }

            engine.requestHistory shouldHaveSize 5
        }
    }

    context("assertMultiStatus()") {
        withTests(
            MultiStatusResponse("missing Content-Type", contentType = null),
            MultiStatusResponse("application/xml", ContentType.Application.Xml),
            MultiStatusResponse("text/xml", ContentType.Text.Xml),
            MultiStatusResponse(
                "non-XML Content-Type with XML body",
                ContentType.Application.OctetStream,
                body = "<?xml version=\"1.0\"><test/>"
            )
        ) { (_, contentType, body) ->
            val headers = contentType?.let { headersOf(HttpHeaders.ContentType, it.toString()) } ?: headersOf()
            val engine = MockEngine { respond(body, HttpStatusCode.MultiStatus, headers) }

            assertMultiStatus(engine)
        }

        test("rejects non-XML Content-Type with non-XML body") {
            val engine = MockEngine {
                respond(
                    "Some error occurred",
                    HttpStatusCode.MultiStatus,
                    headersOf(HttpHeaders.ContentType, "text/plain")
                )
            }

            shouldThrowWithMessage<DavException>("Received non-XML 207 Multi-Status") { assertMultiStatus(engine) }
        }

        test("checks status code, not reason phrase") {
            val engine = statusEngine(HttpStatusCode(403, "Multi-Status"), xmlHeaders)

            shouldThrowWithMessage<DavException>("Expected 207 Multi-Status, got 403 Multi-Status") {
                assertMultiStatus(engine)
            }
        }
    }

})


// helpers

private fun davResource(engine: MockEngine, location: Url = sampleUrl) =
    DavResource(HttpClient(engine) { followRedirects = false }, location)

private fun statusEngine(status: HttpStatusCode = HttpStatusCode.OK, headers: Headers = headersOf()) =
    MockEngine { respond("", status, headers) }

private fun multiStatusEngine(xml: String) =
    MockEngine { respondMultiStatus(xml) }

/** Redirects every request to `/target/`, where it responds with success for [op]. */
private fun redirectEngine(op: Op) =
    MockEngine { request ->
        if (request.url.encodedPath == "/target/")
            respondSuccess(op)
        else
            respondRedirect(HttpStatusCode.Found, "/target/")
    }

private fun MockRequestHandleScope.respondMultiStatus(xml: String): HttpResponseData =
    respond(xml, HttpStatusCode.MultiStatus, xmlHeaders)

private fun MockRequestHandleScope.respondSuccess(op: Op): HttpResponseData =
    if (op.multiStatusResponse)
        respondMultiStatus(emptyMultiStatus)
    else
        respond("", HttpStatusCode.OK)

private fun MockRequestHandleScope.respondRedirect(status: HttpStatusCode, location: String): HttpResponseData =
    respond("", status, headersOf(HttpHeaders.Location, location))

/** Sends a GET request to [sampleUrl] through [DavResource.followRedirects] and returns the resource. */
private suspend fun followRedirects(engine: MockEngine): DavResource {
    val client = HttpClient(engine) { followRedirects = false }
    val dav = DavResource(client, sampleUrl)
    dav.followRedirects(prepareRequest = { client.prepareGet(dav.location) }) {}
    return dav
}

private suspend fun assertMultiStatus(engine: MockEngine) {
    val client = HttpClient(engine)
    val dav = DavResource(client, sampleUrl)
    val response = client.get(dav.location)
    dav.assertMultiStatus(response, response.bodyAsChannel())
}
