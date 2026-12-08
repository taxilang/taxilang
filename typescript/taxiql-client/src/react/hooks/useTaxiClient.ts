import React from 'react';
import {TaxiClient} from '../../core';
import {getTaxiContext} from '../context';

export function useTaxiClient(
  override?: TaxiClient<object>
): TaxiClient<object> {
  const context = React.useContext(getTaxiContext());
  const client = override || context.client;
  if (!client) {
    throw new Error('No TaxiClient found. Wrap your app in <TaxiProvider client={...}>, or pass a client to this hook.');
  }

  return client;
}
