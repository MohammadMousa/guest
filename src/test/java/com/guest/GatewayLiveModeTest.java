package com.guest;

import static org.assertj.core.api.Assertions.assertThat;

import java.lang.reflect.Constructor;
import org.junit.jupiter.api.Test;
import com.guest.payment.gateway.PaymentProperties;
import com.guest.payment.gateway.PaymentGateway;

/** With live mode off, real keys and live addresses must be refused. */
class GatewayLiveModeTest {

    @Test
    void liveStripeKeysNeedLiveMode() throws Exception {
        assertThat(configured("StripeGateway", false, "sk_live_x", "", "", "")).isFalse();
        assertThat(configured("StripeGateway", false, "rk_live_x", "", "", "")).isFalse();
        assertThat(configured("StripeGateway", false, "sk_test_x", "", "", "")).isTrue();
        assertThat(configured("StripeGateway", true, "sk_live_x", "", "", "")).isTrue();
        assertThat(configured("StripeGateway", true, "", "", "", "")).isFalse();
    }

    @Test
    void liveMyFatoorahAddressesNeedLiveMode() throws Exception {
        String test = "https://apitest.myfatoorah.com";
        assertThat(configured("MyFatoorahGateway", false, "", "t", test, "SAR")).isTrue();
        assertThat(configured("MyFatoorahGateway", false, "", "t", "https://api-sa.myfatoorah.com", "SAR")).isFalse();
        assertThat(configured("MyFatoorahGateway", false, "", "t", "https://apitest.myfatoorah.com.evil.example", "SAR"))
                .isFalse();
        assertThat(configured("MyFatoorahGateway", true, "", "t", "https://api-sa.myfatoorah.com", "SAR")).isTrue();
        assertThat(configured("MyFatoorahGateway", true, "", "t", "http://api-sa.myfatoorah.com", "SAR")).isFalse();
        assertThat(configured("MyFatoorahGateway", false, "", "t", test, "")).isFalse();
        assertThat(configured("MyFatoorahGateway", false, "", "", test, "SAR")).isFalse();
    }

    private static boolean configured(String name, boolean live, String stripeKey, String token, String url,
                                      String currency) throws Exception {
        var properties = new PaymentProperties(live, false, "http://localhost:8085",
                new PaymentProperties.Stripe(stripeKey, "https://api.stripe.com"),
                new PaymentProperties.MyFatoorah(token, url, 2, currency));
        Class<?> type = Class.forName("com.guest.payment.gateway." + name);
        Constructor<?> constructor = type.getDeclaredConstructors()[0];
        constructor.setAccessible(true);
        return ((PaymentGateway) constructor.newInstance(properties, null)).isConfigured();
    }
}
