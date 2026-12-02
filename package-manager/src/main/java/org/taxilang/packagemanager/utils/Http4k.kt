package org.taxilang.packagemanager.utils

import org.http4k.core.Response

/**
 * Thrown when a server answers a request with a status other than 2xx.
 */
class HttpRequestFailedException(val response: Response) :
   RuntimeException("Http request failed with ${response.status.code}")
