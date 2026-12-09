// @vitest-environment jsdom
import {act, render, renderHook} from '@testing-library/react';
import * as React from 'react';
import {afterEach, describe, expect, it, vi} from 'vitest';
import {TaxiClient, TaxiProvider, useLazySubscription, useSubscription, useTaxiClient} from '../src';
import type {TypedStream} from '../src';

const stream = {taxiQl: 'stream { Film }'} as TypedStream<{ title: string }>;

type Handlers = Parameters<TaxiClient['subscribe']>[1];

/** A TaxiClient whose subscriptions are driven by the test */
function fakeClient() {
  const subscriptions: { handlers: Handlers, unsubscribe: ReturnType<typeof vi.fn> }[] = [];
  const client = {
    subscribe: (_query: unknown, handlers: Handlers) => {
      const unsubscribe = vi.fn();
      subscriptions.push({handlers, unsubscribe});
      return {unsubscribe};
    }
  } as unknown as TaxiClient;
  const wrapper = ({children}: { children: React.ReactNode }) => <TaxiProvider client={client}>{children}</TaxiProvider>;
  return {subscriptions, wrapper};
}

afterEach(() => {
  vi.restoreAllMocks();
});

describe('useSubscription', () => {
  it('exposes the error as an Error', () => {
    const {subscriptions, wrapper} = fakeClient();
    const {result} = renderHook(() => useSubscription(stream), {wrapper});

    act(() => subscriptions[0].handlers.error?.(new Error('film.Flim is not a defined type')));
    expect(result.current.error).toBeInstanceOf(Error);
    expect(result.current.error?.message).toBe('film.Flim is not a defined type');
    expect(result.current.loading).toBe(false);
  });
});

describe('a stream that cannot start', () => {
  it('is the error of useSubscription and useLazySubscription, not left loading', async () => {
    const client = {
      subscribe: () => {
        throw new Error('The query is undefined');
      }
    } as unknown as TaxiClient;
    const wrapper = ({children}: { children: React.ReactNode }) => <TaxiProvider client={client}>{children}</TaxiProvider>;

    const subscription = renderHook(() => useSubscription(stream), {wrapper});
    expect(subscription.result.current.loading).toBe(false);
    expect(subscription.result.current.error?.message).toBe('The query is undefined');

    const lazy = renderHook(() => useLazySubscription(stream), {wrapper});
    await act(() => lazy.result.current[0]());
    expect(lazy.result.current[1].loading).toBe(false);
    expect(lazy.result.current[1].error?.message).toBe('The query is undefined');
  });
});

describe('useLazySubscription', () => {
  it('clears the previous error when started again, and ends its stream on unmount', () => {
    const {subscriptions, wrapper} = fakeClient();
    const {result, unmount} = renderHook(() => useLazySubscription(stream), {wrapper});

    act(() => void result.current[0]());
    act(() => subscriptions[0].handlers.error?.(new Error('failed')));
    expect(result.current[1].error?.message).toBe('failed');

    act(() => void result.current[0]());
    expect(subscriptions[0].unsubscribe).toHaveBeenCalled();
    expect(result.current[1].error).toBeNull();

    unmount();
    expect(subscriptions[1].unsubscribe).toHaveBeenCalled();
  });
});

describe('useTaxiClient', () => {
  it('throws without a TaxiProvider', () => {
    vi.spyOn(console, 'error').mockImplementation(() => {});
    function Component() {
      useTaxiClient();
      return null;
    }
    expect(() => render(<Component/>)).toThrow('No TaxiClient found');
  });
});
