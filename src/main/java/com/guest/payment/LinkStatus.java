package com.guest.payment;

public enum LinkStatus {
    CREATING, PENDING, PAID, FAILED, EXPIRED, CANCELLED,
    /** The gateway reports a payment that does not match the link. Nothing was recorded; a person must look. */
    NEEDS_REVIEW
}
