package com.aquaruta.application.service;

import com.aquaruta.application.dto.RouteRequestDto;
import com.aquaruta.application.dto.RouteResponseDto;
import com.aquaruta.domain.model.CitizenReport;
import com.aquaruta.domain.model.ReportType;
import com.aquaruta.domain.model.RoutePath;
import com.aquaruta.domain.model.WeatherCell;
import com.aquaruta.domain.repository.CitizenReportRepositoryPort;
import com.aquaruta.domain.repository.WeatherCellRepositoryPort;
import com.aquaruta.domain.strategy.RiskCalculationStrategy;
import com.aquaruta.domain.strategy.RiskStrategyFactory;
import com.aquaruta.infrastructure.graph.AStarRoutingEngine;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

/**
 * Servicio de aplicación para cálculo de rutas viales resilientes a inundaciones.
 */
@Service
public class RoutingService {

    private static final Logger log = LoggerFactory.getLogger(RoutingService.class);

    private final AStarRoutingEngine routingEngine;
    private final WeatherCellRepositoryPort weatherCellRepository;
    private final CitizenReportRepositoryPort reportRepository;
    private final RiskStrategyFactory riskStrategyFactory;

    public RoutingService(AStarRoutingEngine routingEngine,
                          WeatherCellRepositoryPort weatherCellRepository,
                          CitizenReportRepositoryPort reportRepository,
                          RiskStrategyFactory riskStrategyFactory) {
        this.routingEngine = routingEngine;
        this.weatherCellRepository = weatherCellRepository;
        this.reportRepository = reportRepository;
        this.riskStrategyFactory = riskStrategyFactory;
    }

    /**
     * Calcula la ruta óptima entre dos coordenadas.
     */
    public Optional<RouteResponseDto> calculateRoute(RouteRequestDto request) {
        log.info("Calculando ruta: ({}, {}) -> ({}, {}), Modo Resiliente={}",
                request.startLat(), request.startLon(), request.endLat(), request.endLon(), request.isResilientMode());

        // Snapshot completo de la cuadrícula meteorológica para evaluar cada tramo según su ubicación
        List<WeatherCell> weatherCells = weatherCellRepository.findAll();

        // Reportes activos de anegamiento en las últimas 3 horas
        List<CitizenReport> activeFloodReports = reportRepository.findRecentActiveReports(
                ReportType.CALLE_INUNDADA, Instant.now().minus(Duration.ofHours(3)));

        // Seleccionar estrategia de riesgo
        RiskCalculationStrategy strategy = riskStrategyFactory.getStrategy(request.isResilientMode());

        // Ejecutar A* sobre vista ponderada inmutable por petición
        Optional<RoutePath> pathOpt = routingEngine.findShortestPath(
                request.startLat(), request.startLon(),
                request.endLat(), request.endLon(),
                strategy, weatherCells, activeFloodReports);

        return pathOpt.map(path -> {
            List<List<Double>> coords = path.coordinates().stream()
                    .map(p -> List.of(p.latitude(), p.longitude()))
                    .toList();

            return new RouteResponseDto(
                    coords,
                    path.nodeIds(),
                    path.totalDistanceMeters(),
                    path.estimatedTimeMinutes(),
                    path.totalRiskPenaltyScore(),
                    path.blockedStreetsAvoided(),
                    path.averageElevationMsnm(),
                    strategy.getStrategyName()
            );
        });
    }
}
