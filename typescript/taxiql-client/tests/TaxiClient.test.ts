import {afterEach, beforeEach, describe, expect, it, vi} from 'vitest';
import {TaxiClient} from '../src';
import type {TypedQuery} from '../src';

const query = {taxiQl: 'stream { Film }'} as TypedQuery<{ title: string }>;

class FakeWebSocket {
  static last: FakeWebSocket;
  onopen?: () => void;
  onmessage?: (event: { data: string }) => void;
  onerror?: () => void;
  onclose?: (event: { code: number, reason: string }) => void;
  sent: string[] = [];
  closedWith?: number;
  readyState = 0;

  constructor(readonly url: string) {
    FakeWebSocket.last = this;
  }

  send(data: string) {
    this.sent.push(data);
  }

  close(code?: number) {
    this.closedWith = code;
  }

  // Server-side events
  open() {
    this.readyState = 1;
    this.onopen?.();
  }

  receive(message: object) {
    this.onmessage?.({data: JSON.stringify(message)});
  }

  serverClose(code: number, reason = '') {
    this.onclose?.({code, reason});
  }
}

class FakeEventSource {
  static last: FakeEventSource;
  onopen?: () => void;
  onmessage?: (event: { data: string }) => void;
  onerror?: (event: Event) => void;
  closed = false;

  constructor(readonly url: string) {
    FakeEventSource.last = this;
  }

  close() {
    this.closed = true;
  }
}

function client() {
  return new TaxiClient({orbitalServerUrl: 'http://orbital:9022', orgId: 'acme', workspaceId: 'films'});
}

function recordingHandlers() {
  const events: string[] = [];
  return {
    events,
    handlers: {
      next: (value: unknown) => events.push(`next:${JSON.stringify(value)}`),
      error: (error: Error) => events.push(`error:${error.message}`),
      complete: () => events.push('complete'),
    }
  };
}

beforeEach(() => {
  vi.stubGlobal('WebSocket', FakeWebSocket);
  vi.stubGlobal('EventSource', FakeEventSource);
});

afterEach(() => {
  vi.unstubAllGlobals();
});

describe('WebSocket streams', () => {
  it('sends the query to the workspace endpoint and passes on each value', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers);
    const socket = FakeWebSocket.last;

    expect(socket.url).toBe('ws://orbital:9022/api/acme/films/query/taxiql');
    socket.open();
    expect(JSON.parse(socket.sent[0]).query).toBe('stream { Film }');

    socket.receive({typeName: 'Film', value: {title: 'Jaws'}});
    socket.serverClose(1000);
    expect(events).toEqual(['next:{"title":"Jaws"}', 'complete']);
  });

  it('reports a failed query as an error, and not as completion', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers);
    const socket = FakeWebSocket.last;
    socket.open();

    socket.receive({responseStatus: 'ERROR', message: '[Error]: film.Flim is not a defined type'});
    socket.serverClose(1007);
    expect(events).toEqual(['error:[Error]: film.Flim is not a defined type']);
  });

  it('reports a query that fails while running as an error', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers);
    const socket = FakeWebSocket.last;
    socket.open();

    socket.receive({typeName: 'com.orbitalhq.errors.ErrorMessage', value: 'No data sources were found that can return Film'});
    socket.serverClose(1000);
    expect(events).toEqual(['error:No data sources were found that can return Film']);
  });

  it('reports a message that is not an object as an error', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers);
    FakeWebSocket.last.open();

    FakeWebSocket.last.onmessage?.({data: 'null'});
    expect(events).toEqual(['error:Orbital sent an unexpected message: null']);
  });

  it('reports nothing after unsubscribing from an open stream', () => {
    const {events, handlers} = recordingHandlers();
    const subscription = client().subscribe(query, handlers);
    const socket = FakeWebSocket.last;
    socket.open();
    socket.receive({value: {title: 'Jaws'}});

    subscription.unsubscribe();
    socket.serverClose(1000);
    expect(socket.closedWith).toBe(1000);
    expect(events).toEqual(['next:{"title":"Jaws"}']);
  });

  it('reports a connection that never opened as an error naming the URL', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers);

    FakeWebSocket.last.onerror?.();
    FakeWebSocket.last.serverClose(1006);
    expect(events).toEqual(['error:Could not connect to Orbital at ws://orbital:9022/api/acme/films/query/taxiql (code 1006)']);
  });

  it('reports an abnormal close as an error', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers);
    FakeWebSocket.last.open();

    FakeWebSocket.last.serverClose(1011, 'boom');
    expect(events).toEqual(['error:The connection to Orbital at ws://orbital:9022/api/acme/films/query/taxiql closed unexpectedly (code 1011: boom)']);
  });

  it('reports nothing after unsubscribing', () => {
    const {events, handlers} = recordingHandlers();
    const subscription = client().subscribe(query, handlers);
    const socket = FakeWebSocket.last;

    // As in React StrictMode: unmounted before the socket opened. It's closed once it opens,
    // without sending the query.
    subscription.unsubscribe();
    expect(socket.closedWith).toBeUndefined();
    socket.open();
    expect(socket.closedWith).toBe(1000);
    expect(socket.sent).toEqual([]);
    socket.serverClose(1000);
    expect(events).toEqual([]);
  });
});

describe('SSE streams', () => {
  it('passes on each value, and closes rather than reconnecting when the stream ends', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers, 'SSE');
    const source = FakeEventSource.last;

    expect(source.url).toContain('http://orbital:9022/api/acme/films/taxiql?clientQueryId=');
    source.onopen?.();
    source.onmessage?.({data: '{"title":"Jaws"}'});
    source.onerror?.(new Event('error'));
    expect(source.closed).toBe(true);
    expect(events).toEqual(['next:{"title":"Jaws"}', 'complete']);
  });

  it('reports the message of an error event, and closes', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers, 'SSE');
    const source = FakeEventSource.last;

    source.onopen?.();
    source.onerror?.(new MessageEvent('error', {data: '{"message":"[Error]: film.Flim is not a defined type"}'}));
    source.onerror?.(new Event('error'));
    expect(source.closed).toBe(true);
    expect(events).toEqual(['error:[Error]: film.Flim is not a defined type']);
  });

  it("doesn't report an exception from the caller's handler as bad JSON", () => {
    const errors: string[] = [];
    client().subscribe(query, {
      next: () => {
        throw new Error('bug in the app');
      },
      error: (e) => errors.push(e.message),
    }, 'SSE');
    const source = FakeEventSource.last;
    source.onopen?.();

    expect(() => source.onmessage?.({data: '{"title":"Jaws"}'})).toThrow('bug in the app');
    expect(errors).toEqual([]);
    expect(source.closed).toBe(false);
  });

  it('reports a connection that never opened as an error', () => {
    const {events, handlers} = recordingHandlers();
    client().subscribe(query, handlers, 'SSE');

    FakeEventSource.last.onerror?.(new Event('error'));
    expect(FakeEventSource.last.closed).toBe(true);
    expect(events).toEqual(['error:Could not connect to Orbital at http://orbital:9022/api/acme/films/taxiql']);
  });
});

describe('queries', () => {
  it('posts the query and returns the result', async () => {
    const fetchMock = vi.fn().mockResolvedValue(new Response('[{"title":"Jaws"}]', {status: 200}));
    vi.stubGlobal('fetch', fetchMock);

    await expect(client().query(query)).resolves.toEqual([{title: 'Jaws'}]);
    const [url, init] = fetchMock.mock.calls[0];
    expect(url).toMatch(/^http:\/\/orbital:9022\/api\/acme\/films\/taxiql\?clientQueryId=/);
    expect(init.body).toBe('stream { Film }');
  });

  it("uses the message from Orbital's error response", async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response(
      '{"status":400,"message":"The query failed to compile. film.Flim is not a defined type"}', {status: 400})));

    await expect(client().query(query)).rejects.toThrow('The query failed to compile. film.Flim is not a defined type');
  });

  it('falls back to the HTTP status when the error response has no message', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('<html>Bad gateway</html>', {status: 502, statusText: 'Bad Gateway'})));

    await expect(client().query(query)).rejects.toThrow(/Orbital returned HTTP 502 Bad Gateway from http:\/\/orbital:9022\/api\/acme\/films\/taxiql/);
  });

  it('names the URL when Orbital is unreachable', async () => {
    vi.stubGlobal('fetch', vi.fn().mockRejectedValue(new TypeError('Failed to fetch')));

    await expect(client().query(query)).rejects.toThrow(/Could not reach Orbital at http:\/\/orbital:9022\/api\/acme\/films\/taxiql\?clientQueryId=.*: Failed to fetch/);
  });

  it('rethrows a cancellation as is', async () => {
    const controller = new AbortController();
    const reason = new Error('navigated away');
    vi.stubGlobal('fetch', vi.fn().mockImplementation(() => {
      controller.abort(reason);
      return Promise.reject(reason);
    }));

    await expect(client().query(query, controller.signal)).rejects.toBe(reason);
  });

  it('says when a successful response is not JSON', async () => {
    vi.stubGlobal('fetch', vi.fn().mockResolvedValue(new Response('', {status: 200})));

    await expect(client().query(query)).rejects.toThrow(/isn't JSON from http:\/\/orbital:9022\/api\/acme\/films\/taxiql\?clientQueryId=.* \(the body was empty\)/);
  });

  it('explains an undefined query', async () => {
    await expect(client().query(undefined as unknown as TypedQuery<unknown>)).rejects.toThrow(/run taxiql-codegen/);
  });
});
