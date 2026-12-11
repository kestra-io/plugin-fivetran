package io.kestra.plugin.fivetran.connectors;

import java.io.IOException;
import java.net.ConnectException;
import java.net.SocketTimeoutException;
import java.net.UnknownHostException;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeoutException;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import com.github.tomakehurst.wiremock.http.Fault;
import com.github.tomakehurst.wiremock.junit5.WireMockRuntimeInfo;
import com.github.tomakehurst.wiremock.junit5.WireMockTest;
import com.github.tomakehurst.wiremock.stubbing.Scenario;
import com.google.common.collect.ImmutableMap;

import io.kestra.core.http.client.HttpClientRequestException;
import io.kestra.core.http.client.HttpClientResponseException;
import io.kestra.core.http.client.configurations.HttpConfiguration;
import io.kestra.core.http.client.configurations.TimeoutConfiguration;
import io.kestra.core.junit.annotations.KestraTest;
import io.kestra.core.models.property.Property;
import io.kestra.core.models.tasks.retrys.Constant;
import io.kestra.core.models.tasks.retrys.Exponential;
import io.kestra.core.runners.RunContext;
import io.kestra.core.runners.RunContextFactory;

import jakarta.inject.Inject;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.exactly;
import static com.github.tomakehurst.wiremock.client.WireMock.findAll;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.resetAllRequests;
import static com.github.tomakehurst.wiremock.client.WireMock.stubFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.verify;
import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@KestraTest
@WireMockTest
class SyncRetryTest {
    private static final String CONNECTOR_ID = "arriving_atone";
    private static final String SYNC_SCENARIO = "connector-sync-retry";

    @Inject
    private RunContextFactory runContextFactory;

    @Test
    @DisplayName("Should retry a transient 429 while polling and eventually succeed")
    void transient429DuringPollIsRetried(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willSetStateTo("POLLING_RECOVERED")
                .willReturn(aResponse().withStatus(429))
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING_RECOVERED")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody("2026-07-27T13:13:08.389Z", null))
                )
        );

        assertDoesNotThrow(() -> syncTask(wmRuntimeInfo.getHttpBaseUrl()).run(runContext()));
    }

    @Test
    @DisplayName("Should retry a transient 503 while polling and eventually succeed")
    void transient503DuringPollIsRetried(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willSetStateTo("POLLING_RECOVERED")
                .willReturn(aResponse().withStatus(503))
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING_RECOVERED")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody("2026-07-27T13:13:08.389Z", null))
                )
        );

        assertDoesNotThrow(() -> syncTask(wmRuntimeInfo.getHttpBaseUrl()).run(runContext()));
    }

    @Test
    @DisplayName("Should fail without retrying when triggering the sync returns a persistent 500")
    void persistentErrorTriggeringSyncFailsWithoutRetry(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(aResponse().withStatus(500))
        );

        var options = HttpConfiguration.builder()
            .enabledTcpExtendedKeepAlive(Property.ofValue(false))
            .retry(Constant.builder().interval(Duration.ofMillis(10)).maxAttempts(2).build())
            .retryOnStatusCodesByMethod(Property.ofValue(Map.of("POST", List.of(500))))
            .build();
        assertThrows(HttpClientResponseException.class, () -> retryTask(wmRuntimeInfo.getHttpBaseUrl(), options).run(runContext()));

        verify(exactly(1), postRequestedFor(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync")));
    }

    @Test
    @DisplayName("Should wait pollFrequency between status checks")
    void customPollFrequencyIsHonored(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLL_1")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLL_1")
                .willSetStateTo("POLL_2")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLL_2")
                .willSetStateTo("POLL_DONE")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLL_DONE")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody("2026-07-27T13:13:08.389Z", null))
                )
        );

        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .pollFrequency(Property.ofValue(Duration.ofSeconds(1)))
            .maxDuration(Property.ofValue(Duration.ofSeconds(30)))
            .build();

        Instant start = Instant.now();
        assertDoesNotThrow(() -> task.run(runContext()));
        long elapsedMs = Duration.between(start, Instant.now()).toMillis();

        // Two 1s intervals must elapse before the third poll sees completion. Warm-up only adds time,
        // so a lower bound is not flaky, and it would fail if pollFrequency were ignored (sub-second).
        assertTrue(elapsedMs >= 1800, "expected at least two 1s poll intervals, elapsed " + elapsedMs + "ms");
    }

    @Test
    @DisplayName("Should keep polling when a transient failure exhausts the low-level retry")
    void pollLoopAbsorbsExhaustedTransientRetry(WireMockRuntimeInfo wmRuntimeInfo) throws Exception {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willSetStateTo("POLLING_RECOVERED")
                .willReturn(aResponse().withStatus(503))
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING_RECOVERED")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody("2026-07-27T13:13:08.389Z", null))
                )
        );

        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .pollFrequency(Property.ofValue(Duration.ofMillis(100)))
            .maxDuration(Property.ofValue(Duration.ofSeconds(5)))
            .maxAttempts(Property.ofValue(1))
            .build();

        assertDoesNotThrow(() -> task.run(runContext()));
    }

    @Test
    @DisplayName("Should fail fast on a non-transient read error while polling")
    void nonTransientReadFailureDuringPollFailsFast(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willReturn(aResponse().withStatus(404))
        );

        assertThrows(HttpClientResponseException.class, () -> syncTask(wmRuntimeInfo.getHttpBaseUrl()).run(runContext()));
    }

    @Test
    @DisplayName("Should fail fast on a connection-level failure while polling instead of hanging")
    void connectionFailureDuringPollFailsFast(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willReturn(aResponse().withFault(Fault.CONNECTION_RESET_BY_PEER))
        );

        assertThrows(HttpClientRequestException.class, () -> syncTask(wmRuntimeInfo.getHttpBaseUrl()).run(runContext()));
    }

    @Test
    @DisplayName("Request-level retry should recover within a single poll")
    void requestLevelRetryRecoversWithinOnePoll(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willSetStateTo("POLLING_RECOVERED")
                .willReturn(aResponse().withStatus(503))
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING_RECOVERED")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody("2026-07-27T13:13:08.389Z", null))
                )
        );

        // pollFrequency > maxDuration means a second poll iteration can never run, so completion here
        // proves the recovery happened inside a single request() via the retry wrapper.
        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .pollFrequency(Property.ofValue(Duration.ofSeconds(10)))
            .maxDuration(Property.ofValue(Duration.ofSeconds(3)))
            .maxAttempts(Property.ofValue(3))
            .initialRetryDelay(Property.ofValue(Duration.ofMillis(50)))
            .build();

        assertDoesNotThrow(() -> task.run(runContext()));

        // 1 pre-trigger fetch + 2 in-request attempts (503 then 200) on the single poll.
        verify(exactly(3), getRequestedFor(urlEqualTo("/v2/connectors/" + CONNECTOR_ID)));
    }

    @Test
    @DisplayName("Should name the last transient error when polling times out")
    void timeoutNamesLastTransientError(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(connectorBody(null, null))
                )
        );

        stubFor(
            post(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync"))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("POLLING")
                .willReturn(
                    aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody(SYNC_TRIGGERED_BODY)
                )
        );

        stubFor(
            get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))
                .inScenario(SYNC_SCENARIO)
                .whenScenarioStateIs("POLLING")
                .willReturn(aResponse().withStatus(503))
        );

        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .pollFrequency(Property.ofValue(Duration.ofMillis(200)))
            .maxDuration(Property.ofValue(Duration.ofSeconds(2)))
            .maxAttempts(Property.ofValue(1))
            .build();

        TimeoutException thrown = assertThrows(TimeoutException.class, () -> task.run(runContext()));
        assertTrue(thrown.getMessage().contains("last error while polling"), "message was: " + thrown.getMessage());
    }

    @Test
    @DisplayName("A persistent transport failure exhausts the retry and surfaces the real cause, not RetryFailed")
    void transportFailureExhaustsRetryAndSurfacesRealCause() {
        // Port 1 is never bound, so every attempt gets a connection-refused (a ConnectException, classified
        // transient and retried). After the retry is exhausted, request()'s failureFunction must surface the
        // real HttpClientException with the connection-refused cause, not leak RetryUtils' RetryFailed.
        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue("http://127.0.0.1:1"))
            .maxDuration(Property.ofValue(Duration.ofSeconds(5)))
            .maxAttempts(Property.ofValue(3))
            .initialRetryDelay(Property.ofValue(Duration.ofMillis(20)))
            .build();

        HttpClientRequestException thrown = assertThrows(HttpClientRequestException.class, () -> task.run(runContext()));
        // The JDK localizes "Connection refused", so match the cause type rather than the message.
        assertTrue(hasCause(thrown, ConnectException.class), "cause chain of: " + thrown);
    }

    private static boolean hasCause(Throwable throwable, Class<? extends Throwable> type) {
        for (Throwable cause = throwable; cause != null; cause = cause.getCause()) {
            if (type.isInstance(cause)) {
                return true;
            }
        }
        return false;
    }

    @Test
    @DisplayName("Should use options.retry as the plugin retry policy without stacking core's HTTP retry on it")
    void optionsRetryDrivesTheAttemptCount(WireMockRuntimeInfo wmRuntimeInfo) {
        stubFor(get(urlEqualTo("/v2/connectors/" + CONNECTOR_ID)).willReturn(aResponse().withStatus(503)));

        // The HTTP library below core retries a 503 once on its own, so compare with the same task without
        // `options` instead of asserting an absolute count.
        assertThrows(HttpClientResponseException.class, () -> retryTask(wmRuntimeInfo.getHttpBaseUrl(), null).run(runContext()));
        int withoutOptions = findAll(getRequestedFor(urlEqualTo("/v2/connectors/" + CONNECTOR_ID))).size();
        resetAllRequests();

        var options = HttpConfiguration.builder()
            .retry(Exponential.builder().interval(Duration.ofMillis(10)).maxInterval(Duration.ofMillis(50)).maxAttempts(3).build())
            .build();
        assertThrows(HttpClientResponseException.class, () -> retryTask(wmRuntimeInfo.getHttpBaseUrl(), options).run(runContext()));

        // The task's maxAttempts (2) is replaced by options.retry (3), and core's retry is not stacked on top of
        // it: each attempt costs the same number of requests as without options.
        var perAttempt = withoutOptions / 2;
        verify(exactly(perAttempt * 3), getRequestedFor(urlEqualTo("/v2/connectors/" + CONNECTOR_ID)));
    }

    @Test
    void retriesAnExplicitlyConfiguredReadStatus(WireMockRuntimeInfo wmRuntimeInfo) {
        var connector = urlEqualTo("/v2/connectors/" + CONNECTOR_ID);
        stubFor(get(connector).willReturn(aResponse().withStatus(409)));
        var options = HttpConfiguration.builder()
            .enabledTcpExtendedKeepAlive(Property.ofValue(false))
            .retry(Constant.builder().interval(Duration.ofMillis(10)).maxAttempts(2).build())
            .retryOnStatusCodesByMethod(Property.ofValue(Map.of("GET", List.of(409))))
            .build();

        var thrown = assertThrows(HttpClientResponseException.class, () -> retryTask(wmRuntimeInfo.getHttpBaseUrl(), options).run(runContext()));

        assertEquals(409, thrown.getResponse().getStatus().getCode());
        verify(exactly(2), getRequestedFor(connector));
    }

    @Test
    void serverErrorThenTimeoutSharesOneAttemptBudget(WireMockRuntimeInfo wmRuntimeInfo) {
        assertSharedAttemptBudget(false, wmRuntimeInfo);
    }

    @Test
    void timeoutThenServerErrorSharesOneAttemptBudget(WireMockRuntimeInfo wmRuntimeInfo) {
        assertSharedAttemptBudget(true, wmRuntimeInfo);
    }

    private void assertSharedAttemptBudget(boolean timeoutFirst, WireMockRuntimeInfo wmRuntimeInfo) {
        var connector = urlEqualTo("/v2/connectors/" + CONNECTOR_ID);
        var timeout = aResponse().withStatus(200).withFixedDelay(1000);
        var serverError = aResponse().withStatus(500);
        stubFor(
            get(connector).inScenario(SYNC_SCENARIO).whenScenarioStateIs(Scenario.STARTED)
                .willSetStateTo("SECOND_ATTEMPT").willReturn(timeoutFirst ? timeout : serverError)
        );
        stubFor(
            get(connector).inScenario(SYNC_SCENARIO).whenScenarioStateIs("SECOND_ATTEMPT")
                .willReturn(timeoutFirst ? serverError : timeout)
        );
        var options = HttpConfiguration.builder()
            .enabledTcpExtendedKeepAlive(Property.ofValue(false))
            .retry(Constant.builder().interval(Duration.ofMillis(10)).maxAttempts(2).build())
            .timeout(TimeoutConfiguration.builder().readIdleTimeout(Property.ofValue(Duration.ofMillis(350))).build())
            .build();

        var task = retryTask(wmRuntimeInfo.getHttpBaseUrl(), options);
        if (timeoutFirst) {
            var thrown = assertThrows(HttpClientResponseException.class, () -> task.run(runContext()));
            assertEquals(500, thrown.getResponse().getStatus().getCode());
        } else {
            var thrown = assertThrows(HttpClientRequestException.class, () -> task.run(runContext()));
            assertTrue(hasCause(thrown, SocketTimeoutException.class), "cause chain of: " + thrown);
        }
        verify(exactly(2), getRequestedFor(connector));
    }

    private static Sync retryTask(String baseUrl, HttpConfiguration options) {
        return Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(baseUrl))
            .maxAttempts(Property.ofValue(2))
            .initialRetryDelay(Property.ofValue(Duration.ofMillis(10)))
            .options(options)
            .build();
    }

    @Test
    @DisplayName("Should reject maxAttempts below 1 with a clear message instead of an opaque Failsafe error")
    void maxAttemptsBelowOneIsRejected(WireMockRuntimeInfo wmRuntimeInfo) {
        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .maxAttempts(Property.ofValue(0))
            .build();

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));
        assertTrue(thrown.getMessage().contains("maxAttempts must be at least 1"), "message was: " + thrown.getMessage());
    }

    @Test
    @DisplayName("Should reject a non-positive pollFrequency before triggering the sync")
    void pollFrequencyNotPositiveIsRejected(WireMockRuntimeInfo wmRuntimeInfo) {
        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .pollFrequency(Property.ofValue(Duration.ZERO))
            .build();

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));
        assertTrue(thrown.getMessage().contains("pollFrequency must be a positive duration"), "message was: " + thrown.getMessage());
        // Rejected before any HTTP call, so the sync trigger never fired.
        verify(exactly(0), postRequestedFor(urlEqualTo("/v2/connectors/" + CONNECTOR_ID + "/sync")));
    }

    @Test
    @DisplayName("Should reject a non-positive initialRetryDelay")
    void initialRetryDelayNotPositiveIsRejected(WireMockRuntimeInfo wmRuntimeInfo) {
        Sync task = Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(wmRuntimeInfo.getHttpBaseUrl()))
            .initialRetryDelay(Property.ofValue(Duration.ZERO))
            .build();

        IllegalArgumentException thrown = assertThrows(IllegalArgumentException.class, () -> task.run(runContext()));
        assertTrue(thrown.getMessage().contains("initialRetryDelay must be a positive duration"), "message was: " + thrown.getMessage());
    }

    @Test
    @DisplayName("A read timeout or refused connection is transient; a bad host or parse error is not")
    void transientReadFailureClassification() {
        assertTrue(Sync.isTransientReadFailure(new RuntimeException("wrapped", new SocketTimeoutException("read timed out"))));
        assertTrue(Sync.isTransientReadFailure(new RuntimeException("wrapped", new ConnectException("connection refused"))));
        assertFalse(Sync.isTransientReadFailure(new RuntimeException("wrapped", new UnknownHostException("bad-host"))));
        assertFalse(Sync.isTransientReadFailure(new RuntimeException("parse", new IOException("no content"))));
    }

    private Sync syncTask(String baseUrl) {
        return Sync.builder()
            .apiKey(Property.ofValue("dummy-api-key"))
            .apiSecret(Property.ofValue("dummy-api-secret"))
            .connectorId(Property.ofValue(CONNECTOR_ID))
            .baseUrl(Property.ofValue(baseUrl))
            .maxDuration(Property.ofValue(Duration.ofSeconds(5)))
            .maxAttempts(Property.ofValue(2))
            .initialRetryDelay(Property.ofValue(Duration.ofMillis(50)))
            .build();
    }

    private RunContext runContext() {
        return runContextFactory.of(ImmutableMap.of());
    }

    private static final String SYNC_TRIGGERED_BODY = SyncTestFixtures.SYNC_TRIGGERED_BODY;

    private static String connectorBody(String succeededAt, String failedAt) {
        return SyncTestFixtures.connectorBody(CONNECTOR_ID, succeededAt, failedAt, "scheduled");
    }
}
