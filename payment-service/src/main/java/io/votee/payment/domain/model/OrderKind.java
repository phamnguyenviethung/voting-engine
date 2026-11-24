package io.votee.payment.domain.model;

/** A PURCHASE buys a package; a DEBT_SETTLEMENT pays off a chargeback debt and grants no credit. */
public enum OrderKind { PURCHASE, DEBT_SETTLEMENT }
