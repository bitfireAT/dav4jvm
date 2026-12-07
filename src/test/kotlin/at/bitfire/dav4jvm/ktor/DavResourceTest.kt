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
import io.kotest.matchers.collections.shouldContainExactlyInAnyOrder
import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.nulls.shouldNotBeNull
import io.kotest.matchers.shouldBe
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.get
import io.ktor.client.statement.bodyAsChannel
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.Headers
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Url
import io.ktor.http.content.TextContent
import io.ktor.http.headersOf
import kotlinx.coroutines.flow.single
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
    /** sets [DavResource.location] itself (instead of keeping the redirect target) */
    val setsLocation: Boolean = false,
    /** passes `additionalHeaders` on to the method */
    val sendsAdditionalHeaders: Boolean = false,
    val request: suspend DavResource.(additionalHeaders: Headers) -> Unit
) : WithDataTestName {
    override fun dataTestName() = name

    suspend fun call(dav: DavResource, additionalHeaders: Headers = Headers.Empty) = dav.request(additionalHeaders)
}

private val ops = listOf(
    Op("options()", "OPTIONS") { options(followRedirects = true) },
    Op("move()", "MOVE", multiStatusIsError = true, setsLocation = true) { move(sampleDestination, true) {} },
    Op("copy()", "COPY", multiStatusIsError = true) { copy(sampleDestination, true) {} },
    Op("mkCol()", "MKCOL", multiStatusIsError = true, acceptsXml = true, sendsAdditionalHeaders = true) {
        mkCol(null, additionalHeaders = it) {}
    },
    Op("head()", "HEAD") { head {} },
    Op("get()", "GET", sendsAdditionalHeaders = true) { get(it) {} },
    Op("getRange()", "GET", sendsAdditionalHeaders = true) { getRange(0, 1, it) {} },
    Op("post()", "POST", sendsAdditionalHeaders = true) { post(TextContent("body", ContentType.Text.Plain), it) {} },
    Op("put()", "PUT", sendsAdditionalHeaders = true) { put(TextContent("body", ContentType.Text.Plain), it) {} },
    Op("delete()", "DELETE", multiStatusIsError = true, sendsAdditionalHeaders = true) { delete(it) {} },
    Op("propfind()", "PROPFIND", multiStatusResponse = true) { propfind(0, WebDAV.ResourceType).toList() },
    Op("proppatch()", "PROPPATCH", multiStatusResponse = true, acceptsOtherSuccess = true) {
        proppatch(emptyMap(), emptyList()).toList()
    },
    Op("search()", "SEARCH", multiStatusResponse = true) { search("<search/>").toList() }
)

class DavResourceTest : FunSpec({

    // rules that apply to all (or a group of) request methods

    context("sends request method to resource location") {
        withTests(ops) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            with(engine.requestHistory.single()) {
                method.value shouldBe op.verb
                url.encodedPath shouldBe "/dav/"
            }
        }
    }

    context("accepts XML") {
        withTests(ops.filter { it.acceptsXml }) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            engine.requestHistory.single().headers.getAll(HttpHeaders.Accept) shouldBe
                    listOf("application/xml", "text/xml")
        }
    }

    context("sends XML body") {
        withTests(ops.filter { it.multiStatusResponse }) { op ->
            val engine = MockEngine { respondSuccess(op) }

            op.call(davResource(engine))

            engine.requestHistory.single().body.contentType shouldBe DavResource.MIME_XML_UTF8
        }
    }

    context("sends additional headers, also after redirect") {
        withTests(ops.filter { it.sendsAdditionalHeaders }) { op ->
            val engine = MockEngine { request ->
                if (request.url.encodedPath == "/target/")
                    respondSuccess(op)
                else
                    respondRedirect(HttpStatusCode.Found, "/target/")
            }

            op.call(davResource(engine), headersOf(HttpHeaders.IfMatch, "\"ETag\""))

            engine.requestHistory.forAll { it.headers[HttpHeaders.IfMatch] shouldBe "\"ETag\"" }
        }
    }

    context("follows redirects with same method") {
        withContexts(ops) { op ->
            withTests(301, 302, 307, 308) { status ->
                val engine = MockEngine { request ->
                    if (request.url.encodedPath == "/target/")
                        respondSuccess(op)
                    else
                        respondRedirect(HttpStatusCode.fromValue(status), "/target/")
                }

                op.call(davResource(engine))

                engine.requestHistory.map { it.url.encodedPath } shouldBe listOf("/dav/", "/target/")
                engine.requestHistory.forAll { it.method.value shouldBe op.verb }
            }
        }
    }

    context("updates location after redirect") {
        withTests(ops.filter { !it.setsLocation }) { op ->
            val engine = MockEngine { request ->
                if (request.url.encodedPath == "/target/")
                    respondSuccess(op)
                else
                    respondRedirect(HttpStatusCode.Found, "/target/")
            }
            val dav = davResource(engine)

            op.call(dav)

            dav.location shouldBe sampleUrl.resolve("/target/")
        }
    }

    context("rejects redirect from HTTPS to HTTP") {
        withTests(ops) { op ->
            val dav = davResource(MockEngine { respondRedirect(HttpStatusCode.Found, "http://127.0.0.1/dav/") })

            shouldThrowWithMessage<DavException>("Received redirect from HTTPS to HTTP") { op.call(dav) }
        }
    }

    context("rejects redirect without Location") {
        withTests(ops) { op ->
            val dav = davResource(statusEngine(HttpStatusCode.Found))

            shouldThrowWithMessage<DavException>("Redirected without new Location") { op.call(dav) }
        }
    }

    context("stops after ${DavResource.MAX_REDIRECTS} redirects") {
        withTests(ops) { op ->
            val engine = MockEngine { respondRedirect(HttpStatusCode.Found, "/loop/") }

            shouldThrowWithMessage<DavException>("Too many redirects") { op.call(davResource(engine)) }

            engine.requestHistory shouldHaveSize 5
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

    context("invalid Multi-Status response throws DavException") {
        withContexts(ops.filter { it.multiStatusResponse }) { op ->
            test("non-XML body") {
                val dav = davResource(MockEngine {
                    respond(
                        "<html></html>",
                        HttpStatusCode.MultiStatus,
                        headersOf(HttpHeaders.ContentType, "text/html")
                    )
                })

                shouldThrowWithMessage<DavException>("Received non-XML 207 Multi-Status") { op.call(dav) }
            }

            test("malformed XML") {
                val dav = davResource(multiStatusEngine("<malformed-xml>"))

                shouldThrow<DavException> { op.call(dav) }
            }

            test("no multistatus root element") {
                val dav = davResource(multiStatusEngine("<test></test>"))

                shouldThrowWithMessage<DavException>("Multi-Status response didn't contain multistatus XML element") {
                    op.call(dav)
                }
            }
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

            with(engine.requestHistory.single()) {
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
        withTests(
            nameFn = { (overwrite, header) -> "overwrite=$overwrite sends Overwrite: $header" },
            false to "F",
            true to null
        ) { (overwrite, header) ->
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).move(sampleDestination, overwrite) {}

            with(engine.requestHistory.single()) {
                headers[HttpHeaders.Destination] shouldBe sampleDestination.toString()
                headers[HttpHeaders.Overwrite] shouldBe header
            }
        }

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
        withTests(
            nameFn = { (overwrite, header) -> "overwrite=$overwrite sends Overwrite: $header" },
            false to "F",
            true to null
        ) { (overwrite, header) ->
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).copy(sampleDestination, overwrite) {}

            with(engine.requestHistory.single()) {
                headers[HttpHeaders.Destination] shouldBe sampleDestination.toString()
                headers[HttpHeaders.Overwrite] shouldBe header
            }
        }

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

            with(engine.requestHistory.single()) {
                body.contentType shouldBe DavResource.MIME_XML_UTF8
                (body as TextContent).text shouldBe "<mkcol/>"
            }
        }

        test("without body sends no Content-Type") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).mkCol(null) {}

            engine.requestHistory.single().headers[HttpHeaders.ContentType].shouldBeNull()
        }

        test("uses given method name") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine).mkCol("<mkcalendar/>", methodName = "MKCALENDAR") {}

            engine.requestHistory.single().method.value shouldBe "MKCALENDAR"
        }

        test("appends trailing slash to location") {
            val engine = statusEngine(HttpStatusCode.Created)

            davResource(engine, Url("https://127.0.0.1/dav/new")).mkCol(null) {}

            engine.requestHistory.single().url.encodedPath shouldBe "/dav/new/"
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

            with(engine.requestHistory.single()) {
                headers[HttpHeaders.Accept] shouldBe "*/*"
                headers[HttpHeaders.AcceptEncoding] shouldBe "identity"
            }
        }

        test("disableCompression=false sends no Accept-Encoding") {
            val engine = statusEngine()

            davResource(engine).get(disableCompression = false) {}

            engine.requestHistory.single().headers[HttpHeaders.AcceptEncoding].shouldBeNull()
        }
    }

    context("getRange()") {
        test("sends Range header for offset and size") {
            val engine = statusEngine(HttpStatusCode.PartialContent)

            val result = davResource(engine).getRange(100, 342) { "result" }

            result shouldBe "result"
            engine.requestHistory.single().headers[HttpHeaders.Range] shouldBe "bytes=100-441"
        }
    }

    context("post()") {
        test("sends body and returns callback result") {
            val engine = statusEngine()

            val body = TextContent("body", ContentType.parse("application/x-test"))

            val result = davResource(engine).post(body) { "result" }

            result shouldBe "result"
            with(engine.requestHistory.single().body as TextContent) {
                contentType shouldBe ContentType.parse("application/x-test")
                text shouldBe "body"
            }
        }
    }

    context("put()") {
        test("sends body and returns callback result") {
            val engine = statusEngine(HttpStatusCode.Created)

            val body = TextContent("body", ContentType.parse("application/x-test"))

            val result = davResource(engine).put(body) { "result" }

            result shouldBe "result"
            with(engine.requestHistory.single().body as TextContent) {
                contentType shouldBe ContentType.parse("application/x-test")
                text shouldBe "body"
            }
        }
    }

    context("propfind()") {
        withTests(
            nameFn = { (depth, header) -> "depth=$depth sends Depth: $header" },
            0 to "0",
            1 to "1",
            -1 to "infinity"
        ) { (depth, header) ->
            val engine = multiStatusEngine(emptyMultiStatus)

            davResource(engine).propfind(depth, WebDAV.ResourceType).toList()

            engine.requestHistory.single().headers[HttpHeaders.Depth] shouldBe header
        }

        test("emits nothing without response elements") {
            val dav = davResource(multiStatusEngine(emptyMultiStatus))

            val items = dav.propfind(0, WebDAV.ResourceType).toList()

            items.shouldBeEmpty()
        }

        withTests(
            nameFn = { (status, _) -> "response status \"$status\"" },
            "HTTP/1.1 200 OK" to HttpStatusCode.OK,
            "HTTP/1.1 403 Forbidden" to HttpStatusCode.Forbidden,
            "Invalid Status Line" to HttpStatusCode.InternalServerError
        ) { (status, expected) ->
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:'>
                  <response><href>/dav</href><status>$status</status></response>
                </multistatus>
                """
                )
            )

            val (response, relation) = dav.propfind(0, WebDAV.ResourceType).responsesWithRelation().single()

            relation shouldBe HrefRelation.SELF
            response.status shouldBe expected
            response.properties.shouldBeEmpty()
        }

        test("ignores properties of propstat with invalid status") {
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:'>
                  <response>
                    <href>/dav</href>
                    <propstat>
                      <prop><resourcetype><collection/></resourcetype></prop>
                      <status>Invalid Status Line</status>
                    </propstat>
                  </response>
                </multistatus>
                """
                )
            )

            val response = dav.propfind(0, WebDAV.ResourceType).responses().single()

            response.properties.filterIsInstance<ResourceType>().shouldBeEmpty()
        }

        test("assumes 200 OK for propstat without status") {
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:'>
                  <response>
                    <href>/dav</href>
                    <propstat><prop><displayname>Without Status</displayname></prop></propstat>
                  </response>
                </multistatus>
                """
                )
            )

            val response = dav.propfind(0, WebDAV.DisplayName).responses().single()

            response.propstat.single().status.value shouldBe 200
            response[DisplayName::class.java]?.displayName shouldBe "Without Status"
        }

        test("returns properties of successful propstat") {
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:'>
                  <response>
                    <href>/dav</href>
                    <propstat>
                      <prop><resourcetype/><displayname>My DAV Collection</displayname></prop>
                      <status>HTTP/1.1 200 OK</status>
                    </propstat>
                  </response>
                </multistatus>
                """
                )
            )

            val (response, relation) = dav.propfind(0, WebDAV.ResourceType, WebDAV.DisplayName)
                .responsesWithRelation()
                .single()

            response.isSuccess().shouldBeTrue()
            relation shouldBe HrefRelation.SELF
            response[DisplayName::class.java]?.displayName shouldBe "My DAV Collection"
        }

        test("prefers 200 OK value of property in multiple propstats") {
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:'>
                  <response>
                    <href>$sampleUrl</href>
                    <propstat>
                      <prop>
                        <resourcetype><collection/></resourcetype>
                        <displayname>My DAV Collection</displayname>
                      </prop>
                      <status>HTTP/1.1 200 OK</status>
                    </propstat>
                    <propstat>
                      <prop><resourcetype/></prop>
                      <status>HTTP/1.1 404 Not Found</status>
                    </propstat>
                  </response>
                </multistatus>
                """
                )
            )

            val response = dav.propfind(0, WebDAV.ResourceType, WebDAV.DisplayName).responses().single()

            with(response) {
                isSuccess().shouldBeTrue()
                href shouldBe sampleUrl.resolve("/dav/")
                this[ResourceType::class.java].shouldNotBeNull().types.contains(WebDAV.Collection).shouldBeTrue()
                this[DisplayName::class.java]?.displayName shouldBe "My DAV Collection"
            }
        }

        test("resolves hrefs and relations of collection members") {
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

        withTests(
            nameFn = { (name, _, _) -> "207 with $name" },
            Triple("all propstats 2xx is successful", "<status>HTTP/1.1 200 OK</status>", true),
            Triple("a non-2xx propstat has failed", "<status>HTTP/1.1 403 Forbidden</status>", false),
            // status is REQUIRED (RFC 4918 14.22), but missing status is assumed 200 OK for compatibility
            Triple("propstat without status is successful", "", true)
        ) { (_, secondStatus, expected) ->
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:' xmlns:s='sample'>
                  <response>
                    <href>/dav</href>
                    <propstat><prop><s:setThis>Some Value</s:setThis></prop><status>HTTP/1.1 200 OK</status></propstat>
                    <propstat><prop><s:removeThis/></prop>$secondStatus</propstat>
                  </response>
                </multistatus>
                """
                )
            )

            val success = dav.proppatch(
                setProperties = mapOf(Property.Name("sample", "setThis") to "Some Value"),
                removeProperties = listOf(Property.Name("sample", "removeThis"))
            ).allSuccessful()

            success shouldBe expected
        }

        test("207 response refers to resource itself") {
            val dav = davResource(
                multiStatusEngine(
                    """
                <multistatus xmlns='DAV:' xmlns:s='sample'>
                  <response>
                    <href>/dav</href>
                    <propstat><prop><s:setThis>Some Value</s:setThis></prop><status>HTTP/1.1 200 OK</status></propstat>
                  </response>
                </multistatus>
                """
                )
            )

            val (_, relation) = dav.proppatch(
                setProperties = mapOf(Property.Name("sample", "setThis") to "Some Value"),
                removeProperties = emptyList()
            ).responsesWithRelation().single()

            relation shouldBe HrefRelation.SELF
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

            val (response, relation) = davResource(engine).search("<TEST/>").responsesWithRelation().single()

            relation shouldBe HrefRelation.SELF
            response[DisplayName::class.java]?.displayName shouldBe "Found something"
            (engine.requestHistory.single().body as TextContent).text shouldBe "<TEST/>"
        }
    }

    context("assertMultiStatus()") {
        withTests(
            nameFn = { (name, _, _) -> "accepts $name" },
            Triple("missing Content-Type", null, ""),
            Triple("application/xml", ContentType.Application.Xml, ""),
            Triple("text/xml", ContentType.Text.Xml, ""),
            Triple(
                "non-XML Content-Type with XML body",
                ContentType.Application.OctetStream,
                "<?xml version=\"1.0\"><test/>"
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

        test("rejects non-207 status") {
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
    MockEngine { respond(xml, HttpStatusCode.MultiStatus, xmlHeaders) }

private fun MockRequestHandleScope.respondSuccess(op: Op): HttpResponseData =
    if (op.multiStatusResponse)
        respond(emptyMultiStatus, HttpStatusCode.MultiStatus, xmlHeaders)
    else
        respond("", HttpStatusCode.OK)

private fun MockRequestHandleScope.respondRedirect(status: HttpStatusCode, location: String): HttpResponseData =
    respond("", status, headersOf(HttpHeaders.Location, location))

private suspend fun assertMultiStatus(engine: MockEngine) {
    val client = HttpClient(engine)
    val dav = DavResource(client, sampleUrl)
    val response = client.get(dav.location)
    dav.assertMultiStatus(response, response.bodyAsChannel())
}
