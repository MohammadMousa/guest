package com.guest.payment;

import com.guest.common.Errors;
import com.guest.payment.gateway.PaymentGateway;
import com.guest.payment.gateway.PaymentProperties;
import com.guest.payment.gateway.Provider;
import java.net.URI;
import java.util.Arrays;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/** Which gateways the server is set up for, and which the hotel has switched on. */
@Component
class GatewayRegistry {
    /**
     * @param configured the server has usable keys and a return address
     * @param supported  the gateway can take the hotel's currency
     * @param available  staff can create a link with it now
     */
    record GatewayState(Provider provider, boolean configured, boolean supported, boolean enabled, boolean available,
                        boolean liveMode) {}

    private final List<PaymentGateway> gateways;
    private final PaymentProperties properties;
    private final JdbcClient jdbc;

    GatewayRegistry(List<PaymentGateway> gateways, PaymentProperties properties, JdbcClient jdbc) {
        this.gateways = gateways;
        this.properties = properties;
        this.jdbc = jdbc;
    }

    PaymentGateway get(Provider provider) {
        return gateways.stream().filter(g -> g.provider() == provider).findFirst().orElseThrow(Errors::notFound);
    }

    List<GatewayState> states(String currency) {
        return Arrays.stream(Provider.values()).map(p -> state(p, currency)).toList();
    }

    GatewayState state(Provider provider, String currency) {
        PaymentGateway gateway = get(provider);
        boolean configured = gateway.isConfigured() && hasReturnAddress();
        boolean supported = gateway.supports(currency);
        boolean enabled = jdbc.sql("SELECT " + column(provider) + " FROM hotel_settings WHERE id = 1")
                .query(Boolean.class).single();
        return new GatewayState(provider, configured, supported, enabled, configured && supported && enabled,
                properties.liveMode());
    }

    void setEnabled(Provider provider, boolean enabled) {
        jdbc.sql("UPDATE hotel_settings SET " + column(provider) + " = ? WHERE id = 1").param(enabled).update();
    }

    private boolean hasReturnAddress() {
        try {
            URI uri = URI.create(properties.returnBaseUrl());
            return uri.getHost() != null && ("http".equals(uri.getScheme()) || "https".equals(uri.getScheme()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    /** From the enum only, never from input. */
    private static String column(Provider provider) {
        return switch (provider) {
            case STRIPE -> "stripe_enabled";
            case MYFATOORAH -> "myfatoorah_enabled";
        };
    }
}
