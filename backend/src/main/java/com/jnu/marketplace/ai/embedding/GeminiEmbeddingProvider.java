package com.jnu.marketplace.ai.embedding;

import com.fasterxml.jackson.databind.JsonNode;
import com.jnu.marketplace.ai.AiProperties;
import com.jnu.marketplace.ai.AiUnavailableException;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;

import java.util.List;
import java.util.Map;

/**
 * EmbeddingProvider backed by the Google Gemini API (POST /v1beta/models/{model}:embedContent).
 * The Gemini API has a free tier, so this provider works without a paid account.
 *
 * Configuration (all from environment variables, see application.properties):
 * - AI_EMBEDDING_API_KEY: a Gemini API key from Google AI Studio. Sent only in the x-goog-api-key header,
 *   never in the URL, never logged and never put in an exception message.
 * - AI_EMBEDDING_MODEL: defaults to gemini-embedding-001. A leading "models/" is accepted and stripped.
 * - AI_EMBEDDING_DIMENSION: sent as outputDimensionality and verified on the response. gemini-embedding-001
 *   supports 128 to 3072. Google recommends 768, 1536 or 3072. It must match the Qdrant collection.
 * - AI_EMBEDDING_TIMEOUT: connect and read timeout for each request.
 *
 * Vectors with fewer than 3072 dimensions are not normalized by Gemini. That is fine here, because the Qdrant
 * collection uses Cosine distance, which ignores vector length.
 *
 * Failure mapping: every failure (HTTP error, rate limit, timeout, connection failure, malformed response,
 * wrong length) becomes an AiUnavailableException with a short description, and the caller falls back to
 * keyword search.
 */
public class GeminiEmbeddingProvider implements EmbeddingProvider {

    static final String BASE_URL = "https://generativelanguage.googleapis.com";
    public static final String DEFAULT_MODEL = "gemini-embedding-001";

    private final RestClient client;
    private final String model;
    private final int dimension;

    public GeminiEmbeddingProvider(RestClient client, String model, int dimension) {
        this.client = client;
        this.model = stripPrefix(model);
        this.dimension = dimension;
    }

    /** Builds the HTTP client. Building it does not connect. */
    public static RestClient buildClient(AiProperties.Embedding config) {
        return clientBuilder(config).build();
    }

    /** The configured builder, exposed so tests can attach a mock server to the same settings production uses. */
    static RestClient.Builder clientBuilder(AiProperties.Embedding config) {
        SimpleClientHttpRequestFactory requestFactory = new SimpleClientHttpRequestFactory();
        requestFactory.setConnectTimeout(config.timeout());
        requestFactory.setReadTimeout(config.timeout());
        return RestClient.builder()
                .baseUrl(BASE_URL)
                .requestFactory(requestFactory)
                .defaultHeader("x-goog-api-key", config.apiKey())
                .defaultHeader("Content-Type", "application/json");
    }

    @Override
    public boolean isAvailable() {
        return true;
    }

    @Override
    public int dimension() {
        return dimension;
    }

    @Override
    public String modelId() {
        return model;
    }

    @Override
    public float[] embed(String text) {
        Map<String, Object> body = Map.of(
                "model", "models/" + model,
                "content", Map.of("parts", List.of(Map.of("text", text))),
                "outputDimensionality", dimension);

        JsonNode response;
        try {
            response = client.post().uri("/v1beta/models/{model}:embedContent", model)
                    .body(body)
                    .retrieve()
                    .body(JsonNode.class);
        } catch (RestClientResponseException e) {
            throw new AiUnavailableException("Embedding request failed with HTTP " + e.getStatusCode().value());
        } catch (RestClientException e) {
            throw new AiUnavailableException("Embedding provider unreachable or timed out");
        }

        JsonNode values = response == null ? null : response.path("embedding").path("values");
        if (values == null || !values.isArray() || values.isEmpty()) {
            throw new AiUnavailableException("Embedding response did not contain a vector");
        }
        if (values.size() != dimension) {
            throw new AiUnavailableException("Embedding dimension mismatch: configured " + dimension
                    + ", provider returned " + values.size());
        }
        float[] vector = new float[values.size()];
        for (int i = 0; i < vector.length; i++) {
            vector[i] = (float) values.get(i).asDouble();
        }
        return vector;
    }

    private static String stripPrefix(String model) {
        String trimmed = model == null ? "" : model.trim();
        return trimmed.startsWith("models/") ? trimmed.substring("models/".length()) : trimmed;
    }
}
