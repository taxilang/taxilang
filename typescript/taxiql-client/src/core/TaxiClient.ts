import {nanoid} from 'nanoid';
import {TypedQuery} from '../types';

export interface TaxiClientConfig {
  /** Orbital's base URL, eg. http://localhost:9022. Requests go to `${orbitalServerUrl}/api/...` */
  orbitalServerUrl: string,
  /** Base URL for WebSocket queries. Defaults to orbitalServerUrl with http(s) swapped for ws(s) */
  wsOrbitalServerUrl?: string,
  /** The organisation that owns the workspace to query */
  orgId: string,
  /** The Orbital workspace to query */
  workspaceId: string,
}

export type QueryHandlers<T> = {
  next: (data: T) => void // Callback for when new data is received
  error?: (err: Error) => void // Optional callback for errors
  complete?: () => void // Optional callback when the subscription ends
  _unsubscribe?: () => void // Optional internal callback when the stream is unsubscribed from
};


export type TransportMethod = 'WS' | 'SSE' | 'HTTP_MULTIPART'

const NORMAL_CLOSURE = 1000;
// WebSocket.CONNECTING
const WS_CONNECTING = 0;

/** The type of the result Orbital sends over a WebSocket when a query fails while running */
const ERROR_MESSAGE_TYPE = 'com.orbitalhq.errors.ErrorMessage';

function requireQuery(query: TypedQuery<unknown> | undefined): asserts query is TypedQuery<unknown> {
  if (!query) {
    throw new Error('The query is undefined. If it came from taxiQl(...), run taxiql-codegen so queries.ts includes it.');
  }
}

/** The `message` from an Orbital error response (JSON), if there is one */
function errorMessageFrom(body: string): string | undefined {
  try {
    const message = JSON.parse(body)?.message;
    return typeof message === 'string' && message ? message : undefined;
  } catch {
    return undefined;
  }
}

/**
 * Makes sure a stream reports exactly one outcome (an error or completion), and nothing at all
 * once the caller has unsubscribed. Without this, the close event that follows an error, or the
 * events from a connection closed during React StrictMode's double mount, are reported too.
 */
class StreamState<T> {
  private ended = false;

  constructor(private readonly handlers: QueryHandlers<T>, private readonly close: () => void) {
  }

  next(value: T) {
    if (!this.ended) this.handlers.next(value);
  }

  fail(error: Error) {
    this.end(() => this.handlers.error?.(error));
  }

  complete() {
    this.end(() => this.handlers.complete?.());
  }

  unsubscribe() {
    this.end();
    this.handlers._unsubscribe?.();
  }

  private end(report?: () => void) {
    if (this.ended) return;
    this.ended = true;
    this.close();
    report?.();
  }
}

// TODO: TCacheShape, and a caching mechanism still needs to be implemented
//       (see the ApolloClient for prior art)
export class TaxiClient<TCacheShape = null> {
  private readonly orbitalServerUrl: string;
  private readonly wsOrbitalServerUrl: string;
  private readonly orgId: string;
  private readonly workspaceId: string;
  // private cache: any;

  constructor(config: TaxiClientConfig) {
    if (!config.orbitalServerUrl || !config.orgId || !config.workspaceId) {
      throw new Error(`You need to provide an 'orbitalServerUrl', an 'orgId' and a 'workspaceId' in your TaxiClient config`)
    }
    this.orbitalServerUrl = config.orbitalServerUrl;
    this.wsOrbitalServerUrl = config.wsOrbitalServerUrl ?? config.orbitalServerUrl.replace(/^http/, 'ws');
    this.orgId = config.orgId;
    this.workspaceId = config.workspaceId;
    // this.cache = cache
  }

  /**
   * Executes a typed query and returns the result as a promise.
   *
   * @template T - The expected response type of the query.
   *
   * @param query - The `TypedQuery<T>` instance representing the query to execute.
   *
   * @returns A promise that resolves with the query result of type `T`.
   */
  async query<T>(query: TypedQuery<T>, signal?: AbortSignal): Promise<T> {
    return await this.executeTaxiQlQuery(query, signal)
  }

  /**
   * Subscribes to a typed query and handles streaming data updates.
   *
   * @template T - The expected response type of the query.
   *
   * @param query - The `TypedQuery<T>` instance representing the query to execute.
   * @param handlers - An object containing callback functions to handle different events:
   *   - `next` - Called when new data of type `T` is received.
   *   - `error` (optional) - Called when an error occurs.
   *   - `complete` (optional) - Called when the stream is completed.
   *   - `_unsubscribe` (optional) - Internal callback executed on unsubscription.
   * @param transportMethod - The transport method to use, defaulting to `'WS'` (WebSocket).
   *
   * @returns An object with an `unsubscribe` method to stop receiving updates.
   */
  subscribe<T>(
    query: TypedQuery<T>,
    handlers: QueryHandlers<T>,
    transportMethod: TransportMethod = 'WS'
  ): { unsubscribe: () => void } {
    return this.streamTaxiQlQuery<T>(query, handlers, transportMethod)
  }

  /** Builds `${baseUrl}/api/{orgId}/{workspaceId}/${path}` */
  private apiUrl(baseUrl: string, path: string): string {
    const workspacePath = `${encodeURIComponent(this.orgId)}/${encodeURIComponent(this.workspaceId)}`;
    return `${baseUrl.replace(/\/+$/, '')}/api/${workspacePath}/${path}`;
  }

  /**
   * One time execution of queries for 'find'
   */
  private async executeTaxiQlQuery<T>(query: TypedQuery<T>, signal?: AbortSignal): Promise<T> {
    requireQuery(query);
    const clientId = nanoid();

    const url = `${this.apiUrl(this.orbitalServerUrl, 'taxiql')}?clientQueryId=${clientId}`;

    let response: Response;
    try {
      response = await fetch(url, {
        method: 'POST',
        headers: {
          // The body is the raw TaxiQL source, not JSON
          'Content-Type': 'text/plain',
          'Accept': 'application/json',
        },
        body: query.taxiQl,
        signal
      });
    } catch (e: any) {
      // Cancelled by the caller (eg. useQuery on unmount): rethrow as is
      if (signal?.aborted || e?.name === 'AbortError') throw e;
      throw new Error(`Could not reach Orbital at ${url}: ${e?.message ?? e}`);
    }

    let body: string;
    try {
      body = await response.text();
    } catch (e: any) {
      if (signal?.aborted || e?.name === 'AbortError') throw e;
      throw new Error(`The connection to Orbital at ${url} failed while reading the response: ${e?.message ?? e}`);
    }
    if (!response.ok) {
      throw new Error(errorMessageFrom(body) ?? `Orbital returned HTTP ${response.status} ${response.statusText} from ${url}`);
    }
    try {
      return JSON.parse(body) as T;
    } catch (e) {
      const excerpt = body.trim() ? `: ${body.slice(0, 200)}` : ' (the body was empty)';
      throw new Error(`Orbital returned a response that isn't JSON from ${url}${excerpt}`);
    }
  }

  /**
   * Initiates a subscription to a TaxiQL query.
   * Should be able to be used for both 'find' and 'stream' queries
   */
  private streamTaxiQlQuery<T>(
    query: TypedQuery<T>,
    handlers: QueryHandlers<T>,
    transportMethod: TransportMethod
  ): { unsubscribe: () => void } {
    switch (transportMethod) {
      case 'WS':
        return this.streamWithWebSocket<T>(query, handlers);
      case 'SSE':
        return this.streamWithSSE<T>(query, handlers);
      case 'HTTP_MULTIPART':
        return this.streamWithHTTPMultipart<T>(query, handlers)
    }
  }

  /**
   * Stream using Server-Sent Events (SSE).
   * @param query - The TypedQuery object containing the subscription query.
   * @param handlers - An object containing next, error, complete and _unsubscribe callbacks.
   * @returns An object with an unsubscribe method to terminate the subscription.
   */
  private streamWithSSE<T>(
    query: TypedQuery<T>,
    handlers: QueryHandlers<T>
  ): { unsubscribe: () => void } {
    requireQuery(query);
    const clientQueryId = nanoid();
    const baseUrl = this.apiUrl(this.orbitalServerUrl, 'taxiql');
    const eventSource = new EventSource(`${baseUrl}?clientQueryId=${clientQueryId}&query=${encodeURIComponent(query.taxiQl)}`);
    const stream = new StreamState(handlers, () => eventSource.close());
    let opened = false;

    eventSource.onopen = () => {
      opened = true;
    };

    eventSource.onmessage = (event) => {
      let value: T;
      try {
        value = JSON.parse(event.data);
      } catch (e) {
        stream.fail(new Error(`Orbital sent a message that isn't JSON: ${String(event.data).slice(0, 200)}`));
        return;
      }
      // Outside the try, so an exception from the caller's handler isn't reported as bad JSON
      stream.next(value);
    };

    eventSource.onerror = (event) => {
      if (event instanceof MessageEvent && event.data) {
        // Orbital sends a failed query as an event named "error"
        stream.fail(new Error(errorMessageFrom(event.data) ?? 'The query failed'));
      } else if (opened) {
        // The server closed the stream once the query finished. EventSource would reconnect,
        // and run the query again, so close it instead.
        stream.complete();
      } else {
        stream.fail(new Error(`Could not connect to Orbital at ${baseUrl}`));
      }
    };

    return {
      unsubscribe: () => stream.unsubscribe(),
    };
  }

  /**
   * Stream using WebSockets.
   * @param query - The TypedQuery object containing the subscription query.
   * @param handlers - An object containing next, error, complete and _unsubscribe callbacks.
   * @returns An object with an unsubscribe method to terminate the subscription.
   */
  private streamWithWebSocket<T>(
    query: TypedQuery<T>,
    handlers: QueryHandlers<T>
  ): { unsubscribe: () => void } {
    requireQuery(query);
    const url = this.apiUrl(this.wsOrbitalServerUrl, 'query/taxiql');
    const websocket = new WebSocket(url);
    const clientQueryId = nanoid();
    const stream = new StreamState(handlers, () => {
      if (websocket.readyState === WS_CONNECTING) {
        // Closing a socket that's still connecting makes the browser log a warning (React StrictMode
        // does this on every mount), so close it once it opens instead, without sending the query
        websocket.onopen = () => websocket.close(NORMAL_CLOSURE);
      } else {
        websocket.close(NORMAL_CLOSURE);
      }
    });
    let opened = false;

    websocket.onopen = () => {
      opened = true;
      websocket.send(JSON.stringify({ query: query.taxiQl, clientQueryId }));
    };

    websocket.onmessage = (event) => {
      let message: any;
      try {
        message = JSON.parse(event.data);
      } catch (e) {
        stream.fail(new Error(`Orbital sent a message that isn't JSON: ${String(event.data).slice(0, 200)}`));
        return;
      }
      if (message === null || typeof message !== 'object') {
        stream.fail(new Error(`Orbital sent an unexpected message: ${String(event.data).slice(0, 200)}`));
      } else if (message.responseStatus === 'ERROR') {
        // The query couldn't start, eg. it doesn't compile
        stream.fail(new Error(message.message ?? 'The query failed'));
      } else if (message.typeName === ERROR_MESSAGE_TYPE) {
        // The query failed while running. Orbital sends this as a result, then closes normally.
        stream.fail(new Error(typeof message.value === 'string' ? message.value : 'The query failed'));
      } else {
        stream.next(message.value);
      }
    };

    // A WebSocket error event says nothing about the cause, and is always followed by a close
    // event with a code, so failures are reported from onclose.
    websocket.onclose = (event) => {
      const reason = event.reason ? `: ${event.reason}` : '';
      if (event.code === NORMAL_CLOSURE) {
        stream.complete();
      } else if (!opened) {
        stream.fail(new Error(`Could not connect to Orbital at ${url} (code ${event.code}${reason})`));
      } else {
        stream.fail(new Error(`The connection to Orbital at ${url} closed unexpectedly (code ${event.code}${reason})`));
      }
    };

    return {
      unsubscribe: () => stream.unsubscribe(),
    };
  }

  // TODO: get the server side implementation of HTTP multipart working,
  //       and test with the below rudimentary implementation
  /**
   * Subscribes to a TaxiQL query using HTTP multipart responses.
   * This allows receiving real-time updates using Orbital incremental delivery over HTTP.
   * @param query - The TypedQuery object containing the subscription query.
   * @param handlers - An object containing next, error, complete and _unsubscribe callbacks.
   * @returns An object with an unsubscribe method to terminate the subscription.
   */
  streamWithHTTPMultipart<T>(
    query: TypedQuery<T>,
    handlers: QueryHandlers<T>
  ): { unsubscribe: () => void } {
    requireQuery(query);
    // Create an AbortController to allow stopping the request when unsubscribing
    const controller = new AbortController();
    const { signal } = controller;


    fetch(this.apiUrl(this.orbitalServerUrl, 'taxiql'), {
      method: 'POST',
      headers: {
        'Content-Type': 'application/json',
        'Accept': 'multipart/mixed', // Request a multipart response from the server
      },
      body: JSON.stringify({ query: query.taxiQl }), // Send the subscription query
      signal, // Attach the abort signal to allow cancellation
    })
      .then(async (response) => {
        if (!response.ok || !response.body) {
          throw new Error(`HTTP error! Status: ${response.status}`);
        }

        // Create a reader to process the response stream
        const reader = response.body.getReader();
        const decoder = new TextDecoder();
        let buffer = ''; // Buffer to accumulate chunks of the response

        while (true) {
          const { done, value } = await reader.read();
          if (done) break; // Stop reading when the stream is complete

          buffer += decoder.decode(value, { stream: true }); // Decode received chunks

          let boundaryIndex;
          // Process the response in chunks based on multipart boundaries
          while ((boundaryIndex = buffer.indexOf('\r\n--')) !== -1) {
            const part = buffer.slice(0, boundaryIndex);
            buffer = buffer.slice(boundaryIndex + 2); // Remove processed part from buffer

            if (part.trim()) {
              try {
                // Extract JSON content from the multipart response
                const json = part.split('\r\n\r\n')[1].trim();
                const result = JSON.parse(json);

                // Call the `next` handler with the new data
                handlers.next(result.data);
              } catch (err) {
                // Call the `error` handler if JSON parsing fails
                handlers.error?.(err instanceof Error ? err : new Error(String(err)));
              }
            }
          }
        }

        // Call the `complete` handler when the response stream ends
        handlers.complete?.();
      })
      .catch((err) => {
        // Ignore abort errors (these occur when the user unsubscribes)
        if (err.name !== 'AbortError') {
          handlers.error?.(err);
        }
      });

    return {
      /**
       * Unsubscribes from the subscription by aborting the HTTP request.
       * This stops further responses from being processed.
       */
      unsubscribe: () => {
        controller.abort()
        handlers._unsubscribe?.()
      },
    };
  }
}
