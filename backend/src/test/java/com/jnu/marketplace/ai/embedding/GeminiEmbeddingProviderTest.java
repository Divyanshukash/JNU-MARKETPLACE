package com.jnu.marketplace.ai.embedding;

import com.jnu.marketplace.ai.AiProperties;
import com.jnu.marketplace.ai.AiUnavailableException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

import java.net.SocketTimeoutException;
import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.jsonPath;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withServerError;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

/**
 * Exercises the Gemini embedding call against a mock server. No network and no real key are used.
 */
class GeminiEmbeddingProviderTest {

    private static final String MODEL = "gemini-embedding-001";
    private static final String URL =
            "https://generativelanguage.googleapis.com/v1beta/models/" + MODEL + ":embedContent";
    private static final String KEY = "gemini-test-placeholder-key";

    private MockRestServiceServer server;
    private GeminiEmbeddingProvider provider;

    @BeforeEach
    void setUp() {
        AiProperties.Embedding config = new AiProperties.Embedding("gemini", MODEL, KEY, Duration.ofSeconds(3), 3);
        RestClient.Builder builder = GeminiEmbeddingProvider.clientBuilder(config);
        server = MockRestServiceServer.bindTo(builder).build();
        provider = new GeminiEmbeddingProvider(builder.build(), MODEL, 3);
    }

    @Test
    void sendsModelTextDimensionAndHeaderKeyAndReturnsTheVector() {
        server.expect(requestTo(URL)).andExpect(method(HttpMethod.POST))
                .andExpect(header("x-goog-api-key", KEY))
                .andExpect(jsonPath("$.model").value("models/" + MODEL))
                .andExpect(jsonPath("$.content.parts[0].text").value("vintage bicycle"))
                .andExpect(jsonPath("$.outputDimensionality").value(3))
                .andRespond(withSuccess(
                        "{\"embedding\":{\"values\":[0.25,-0.5,1.0]}}",
                        MediaType.APPLICATION_JSON));

        float[] vector = provider.embed("vintage bicycle");

        assertThat(vector).containsExactly(0.25f, -0.5f, 1.0f);
        assertThat(provider.modelId()).isEqualTo(MODEL);
        assertThat(provider.dimension()).isEqualTo(3);
        server.verify();
    }

    @Test
    void keyIsNeverPutInTheUrl() {
        server.expect(request -> assertThat(request.getURI().toString()).doesNotContain(KEY))
                .andRespond(withSuccess("{\"embedding\":{\"values\":[1,2,3]}}", MediaType.APPLICATION_JSON));

        provider.embed("x");
        server.verify();
    }

    @Test
    void modelsPrefixIsStripped() {
        GeminiEmbeddingProvider prefixed = new GeminiEmbeddingProvider(RestClient.create(), "models/" + MODEL, 3);
        assertThat(prefixed.modelId()).isEqualTo(MODEL);
    }

    @Test
    void wrongLengthVectorIsRejected() {
        server.expect(requestTo(URL))
                .andRespond(withSuccess("{\"embedding\":{\"values\":[0.1,0.2]}}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> provider.embed("x"))
                .isInstanceOf(AiUnavailableException.class)
                .hasMessageContaining("dimension mismatch");
    }

    @Test
    void malformedResponseIsRejected() {
        server.expect(requestTo(URL))
                .andRespond(withSuccess("{}", MediaType.APPLICATION_JSON));

        assertThatThrownBy(() -> provider.embed("x"))
                .isInstanceOf(AiUnavailableException.class)
                .hasMessageContaining("did not contain a vector");
    }

    @Test
    void rateLimitBecomesUnavailableWithStatusOnlyAndNoKey() {
        server.expect(requestTo(URL)).andRespond(withStatus(org.springframework.http.HttpStatus.TOO_MANY_REQUESTS));

        assertThatThrownBy(() -> provider.embed("x"))
                .isInstanceOf(AiUnavailableException.class)
                .hasMessage("Embedding request failed with HTTP 429")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain(KEY));
    }

    @Test
    void serverErrorBecomesUnavailable() {
        server.expect(requestTo(URL)).andRespond(withServerError());

        assertThatThrownBy(() -> provider.embed("x"))
                .isInstanceOf(AiUnavailableException.class)
                .hasMessage("Embedding request failed with HTTP 500");
    }

    @Test
    void timeoutBecomesUnavailableWithoutInfrastructureDetail() {
        server.expect(requestTo(URL))
                .andRespond(withException(new SocketTimeoutException("read timed out against googleapis.com")));

        assertThatThrownBy(() -> provider.embed("x"))
                .isInstanceOf(AiUnavailableException.class)
                .hasMessage("Embedding provider unreachable or timed out")
                .satisfies(e -> assertThat(e.getMessage()).doesNotContain("googleapis").doesNotContain(KEY));
    }
}
