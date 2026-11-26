package com.guest.payment;

import com.guest.payment.gateway.PaymentProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * Asks the gateways about open links, so payments are confirmed even though they cannot reach this
 * server with a webhook. Assumes one API instance.
 */
@Configuration
@EnableScheduling
class PaymentReconciler {
    private final PaymentLinkService links;
    private final PaymentProperties properties;

    PaymentReconciler(PaymentLinkService links, PaymentProperties properties) {
        this.links = links;
        this.properties = properties;
    }

    @Scheduled(fixedDelay = 2000, initialDelay = 5000)
    void run() {
        if (properties.reconcilerEnabled()) links.checkDueLinks();
    }
}
