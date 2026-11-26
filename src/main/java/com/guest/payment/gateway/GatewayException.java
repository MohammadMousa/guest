package com.guest.payment.gateway;

/** The gateway could not be reached or gave an unusable reply. The message must hold no secrets or customer data. */
public class GatewayException extends RuntimeException {
    public GatewayException(String message) {
        super(message);
    }
}
