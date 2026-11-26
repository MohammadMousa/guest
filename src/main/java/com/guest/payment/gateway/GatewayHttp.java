package com.guest.payment.gateway;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import org.springframework.stereotype.Component;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Shared HTTP calls. Request and reply bodies are never logged: they hold payment links and customer data. */
@Component
class GatewayHttp {
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(5)).build();
    final JsonMapper json = JsonMapper.builder().build();

    JsonNode send(String name, HttpRequest.Builder request) {
        try {
            HttpResponse<String> response = client.send(request.timeout(Duration.ofSeconds(15)).build(),
                    HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() / 100 != 2) {
                throw new GatewayException(name + " answered " + response.statusCode());
            }
            return json.readTree(response.body());
        } catch (IOException | JacksonException e) {
            throw new GatewayException(name + " could not be reached or sent an unreadable reply ("
                    + e.getClass().getSimpleName() + ")");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new GatewayException(name + " call was interrupted");
        }
    }

    static HttpRequest.Builder request(String baseUrl, String path, String bearer) {
        return HttpRequest.newBuilder(URI.create(baseUrl.replaceAll("/+$", "") + path))
                .header("Authorization", "Bearer " + bearer);
    }
}
