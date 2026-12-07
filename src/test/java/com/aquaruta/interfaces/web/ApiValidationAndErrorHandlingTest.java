package com.aquaruta.interfaces.web;

import com.aquaruta.application.dto.ReportResponseDto;
import com.aquaruta.application.dto.RouteRequestDto;
import com.aquaruta.application.dto.RouteResponseDto;
import com.aquaruta.application.dto.SimulationRainDto;
import com.aquaruta.application.service.MapIngestionService;
import com.aquaruta.application.service.RoutingService;
import com.aquaruta.application.service.SimulationService;
import com.aquaruta.application.service.WaterOutageService;
import com.aquaruta.domain.model.GraphDataSource;
import com.aquaruta.domain.model.RoadNode;
import com.aquaruta.infrastructure.graph.RoadNetworkGraph;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicReference;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.not;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(controllers = {RoutingController.class, ReportController.class, SimulationController.class, IngestionController.class})
class ApiValidationAndErrorHandlingTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private StubControl stubControl;

    @BeforeEach
    void resetStubs() {
        stubControl.reportsThrow.set(null);
        stubControl.rainThrow.set(null);
    }

    @Test
    @DisplayName("GET /api/v1/routes debe vincular query params y usar resilientMode=true por defecto")
    void testGetRouteValidBinding() throws Exception {
        mockMvc.perform(get("/api/v1/routes")
                        .param("startLat", "17.99")
                        .param("startLon", "-92.93")
                        .param("endLat", "17.98")
                        .param("endLon", "-92.91"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.strategyUsed").value("FLOOD_RESILIENT_RISK_STRATEGY"));
    }

    @Test
    @DisplayName("GET /api/v1/routes con latitud fuera de rango o parámetros faltantes debe retornar 400")
    void testGetRouteInvalidCoordinatesReturns400() throws Exception {
        mockMvc.perform(get("/api/v1/routes")
                        .param("startLat", "999")
                        .param("startLon", "-92.93")
                        .param("endLat", "17.98")
                        .param("endLon", "-92.91"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(get("/api/v1/routes"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    @DisplayName("POST /api/v1/reports con JSON malformado, enum inválido o latitud fuera de rango debe retornar 400")
    void testCreateReportInvalidPayloadsReturn400() throws Exception {
        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{invalid-json"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reportType\":\"TIPO_INEXISTENTE\",\"description\":\"Agua\",\"latitude\":17.99,\"longitude\":-92.92}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));

        mockMvc.perform(post("/api/v1/reports")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"reportType\":\"CORTE_AGUA\",\"description\":\"Agua\",\"latitude\":120.0,\"longitude\":-92.92}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    @DisplayName("POST /api/v1/simulation/rain con cuadrante inexistente debe retornar 400")
    void testSimulationUnknownQuadrantReturns400() throws Exception {
        stubControl.rainThrow.set(new IllegalArgumentException("Cuadrante meteorológico no encontrado: NO_EXISTE"));

        mockMvc.perform(post("/api/v1/simulation/rain")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"quadrantId\":\"NO_EXISTE\",\"precipitationMmH\":50.0}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.status").value(400));
    }

    @Test
    @DisplayName("Errores internos no controlados deben retornar 500 sin exponer el mensaje interno")
    void testUnhandledExceptionReturnsSafe500() throws Exception {
        stubControl.reportsThrow.set(new RuntimeException("jdbc:postgresql://secret-internal-stacktrace"));

        mockMvc.perform(get("/api/v1/reports"))
                .andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.status").value(500))
                .andExpect(content().string(not(containsString("secret-internal-stacktrace"))));
    }

    @Test
    @DisplayName("Recursos estáticos inexistentes como favicon.ico deben retornar 404 limpio")
    void testMissingStaticResourceReturns404() throws Exception {
        mockMvc.perform(get("/favicon.ico"))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.status").value(404));
    }

    @Test
    @DisplayName("Endpoints de ingesta deben exponer source, nodesInRam y edgesInRam")
    void testIngestionStatusAndReingestExposeSource() throws Exception {
        mockMvc.perform(get("/api/v1/ingestion/status"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.source").value("OSM_SNAPSHOT"))
                .andExpect(jsonPath("$.nodesInRam").value(2));

        mockMvc.perform(post("/api/v1/ingestion/reingest"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SUCCESS"))
                .andExpect(jsonPath("$.source").value("OSM_SNAPSHOT"))
                .andExpect(jsonPath("$.nodesInRam").value(2));
    }

    static class StubControl {
        final AtomicReference<RuntimeException> reportsThrow = new AtomicReference<>();
        final AtomicReference<RuntimeException> rainThrow = new AtomicReference<>();
    }

    @TestConfiguration
    static class StubConfig {
        @Bean
        StubControl stubControl() {
            return new StubControl();
        }

        @Bean
        RoadNetworkGraph roadNetworkGraph() {
            RoadNetworkGraph graph = new RoadNetworkGraph();
            graph.replaceGraph(
                    List.of(new RoadNode(1L, 17.99, -92.93, 8.0), new RoadNode(2L, 17.98, -92.92, 8.0)),
                    List.of(),
                    GraphDataSource.OSM_SNAPSHOT);
            return graph;
        }

        @Bean
        MapIngestionService mapIngestionService() {
            return new MapIngestionService(null, null, null, null, null) {
                @Override
                public void initializeOnStartup() {
                }

                @Override
                public GraphDataSource ingestAndPersist() {
                    return GraphDataSource.OSM_SNAPSHOT;
                }

                @Override
                public GraphDataSource loadGraphFromDatabase() {
                    return GraphDataSource.OSM_SNAPSHOT;
                }
            };
        }

        @Bean
        RoutingService routingService() {
            return new RoutingService(null, null, null, null) {
                @Override
                public Optional<RouteResponseDto> calculateRoute(RouteRequestDto request) {
                    return Optional.of(new RouteResponseDto(
                            List.of(List.of(request.startLat(), request.startLon()), List.of(request.endLat(), request.endLon())),
                            List.of(1L, 2L),
                            500.0, 1.5, 0.0, 0, 9.0,
                            request.isResilientMode() ? "FLOOD_RESILIENT_RISK_STRATEGY" : "NORMAL_WEATHER_STRATEGY"));
                }
            };
        }

        @Bean
        WaterOutageService waterOutageService(StubControl control) {
            return new WaterOutageService(null, null, null) {
                @Override
                public List<ReportResponseDto> getAllReports() {
                    RuntimeException ex = control.reportsThrow.get();
                    if (ex != null) {
                        throw ex;
                    }
                    return List.of();
                }
            };
        }

        @Bean
        SimulationService simulationService(StubControl control) {
            return new SimulationService(null, null, true) {
                @Override
                public void injectRain(SimulationRainDto dto) {
                    RuntimeException ex = control.rainThrow.get();
                    if (ex != null) {
                        throw ex;
                    }
                }
            };
        }
    }
}
