package com.kayple.booking;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
class SmsTransport {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3)).build();
    private final ObjectMapper json;
    private final URI messages;
    private final String key;

    SmsTransport(ObjectMapper json, @Value("${app.sms.url}") String url, @Value("${app.sms.key}") String key,
                 @Value("${app.sms.enabled}") boolean enabled) {
        if (enabled && key.isBlank()) throw new IllegalStateException("SMS_API_KEY must be configured");
        this.json = json;
        this.messages = URI.create(url.replaceAll("/+$", "") + "/v1/messages");
        this.key = key;
    }

    record Payload(String to, String text) {}
    record Reply(int status, String error, String messageId, long retryAfter) {}

    Reply send(SmsWorker.Event event) throws IOException, InterruptedException {
        var request = request(messages).header("Content-Type", "application/json")
                .header("Idempotency-Key", event.id())
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(new Payload(event.phone(), event.body()))))
                .build();
        var response = http.send(request, HttpResponse.BodyHandlers.ofString());
        JsonNode body;
        try {
            body = json.readTree(response.body());
        } catch (IOException e) {
            body = null;
        }
        if (body == null) body = json.createObjectNode();
        return new Reply(response.statusCode(), body.path("error").asText(), body.path("messageId").asText(),
                retrySeconds(response.headers().firstValue("Retry-After").orElse("")));
    }

    Optional<String> receipt(SmsWorker.Event event) throws IOException, InterruptedException {
        var response = http.send(request(URI.create(messages + "?limit=100")).GET().build(),
                HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) return Optional.empty();
        JsonNode result = json.readTree(response.body());
        if (result == null) return Optional.empty();
        JsonNode entries = result.isArray() ? result : result.path("messages");
        if (!entries.isArray()) entries = result.path("items");
        for (JsonNode entry : entries) {
            if (event.phone().equals(entry.path("to").asText()) && event.body().equals(entry.path("text").asText())
                    && "SENT".equals(entry.path("status").asText())) {
                String id = entry.path("messageId").asText();
                if (!id.isBlank()) return Optional.of(id);
            }
        }
        return Optional.empty();
    }

    private HttpRequest.Builder request(URI uri) {
        return HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(12)).header("Authorization", "Bearer " + key);
    }

    private static long retrySeconds(String value) {
        try {
            return Math.max(0, Math.min(86_400, Long.parseLong(value)));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
