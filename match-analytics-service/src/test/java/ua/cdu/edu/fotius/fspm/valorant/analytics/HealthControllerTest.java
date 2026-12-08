package ua.cdu.edu.fotius.fspm.valorant.analytics;

import io.micronaut.http.HttpRequest;
import io.micronaut.http.HttpStatus;
import io.micronaut.http.client.HttpClient;
import io.micronaut.http.client.annotation.Client;
import io.micronaut.test.extensions.junit5.annotation.MicronautTest;
import jakarta.inject.Inject;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

@MicronautTest
class HealthControllerTest {

    @Inject
    @Client("/")
    HttpClient client;

    @Test
    void testHealthEndpointReturns200() {
        var res = client.toBlocking().exchange(HttpRequest.GET("/api/v1/health"), String.class);
        assertEquals(HttpStatus.OK, res.getStatus());
        assertTrue(res.body().contains("\"status\":\"UP\""));
        assertTrue(res.body().contains("\"database\":\"UP\""));
    }
}