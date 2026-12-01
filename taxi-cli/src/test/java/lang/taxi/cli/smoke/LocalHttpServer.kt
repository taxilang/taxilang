package lang.taxi.cli.smoke

import com.sun.net.httpserver.HttpServer
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList

/**
 * A small HTTP server on a free local port, standing in for a remote server the CLI talks to
 * (a package repository, TaxiHub, the Orbital start script host). It answers every request with
 * [respond], and records what it was sent.
 *
 * ```
 * LocalHttpServer { request -> LocalHttpServer.Response(201) }.use { server -> ... server.url ... server.requests }
 * ```
 */
class LocalHttpServer(private val respond: (Request) -> Response) : AutoCloseable {
   data class Request(
      val method: String,
      val path: String,
      val contentType: String?,
      val body: ByteArray,
      /** Header names are lower case */
      val headers: Map<String, String> = emptyMap(),
   ) {
      override fun toString() = "$method $path"
   }

   class Response(val status: Int, val body: ByteArray, val contentType: String = "text/plain") {
      constructor(status: Int, body: String = "", contentType: String = "text/plain") : this(status, body.toByteArray(), contentType)
   }

   // Bound to 127.0.0.1 explicitly, to match [url]. The loopback address can be ::1 instead
   private val server = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), 0), 0)
   private val received = CopyOnWriteArrayList<Request>()

   /** Every request received so far, in order */
   val requests: List<Request> get() = received.toList()

   val url: String get() = "http://127.0.0.1:${server.address.port}"

   init {
      server.createContext("/") { exchange ->
         exchange.use {
            val request = Request(
               method = exchange.requestMethod,
               path = exchange.requestURI.toString(),
               contentType = exchange.requestHeaders.getFirst("Content-Type"),
               body = exchange.requestBody.readBytes(),
               headers = exchange.requestHeaders.entries.associate { (name, values) -> name.lowercase() to values.joinToString(",") },
            )
            received.add(request)
            val response = respond(request)
            val body = response.body
            exchange.responseHeaders.add("Content-Type", response.contentType)
            exchange.sendResponseHeaders(response.status, if (body.isEmpty()) -1 else body.size.toLong())
            if (body.isNotEmpty()) {
               exchange.responseBody.write(body)
            }
         }
      }
      server.start()
   }

   override fun close() {
      server.stop(0)
   }
}
