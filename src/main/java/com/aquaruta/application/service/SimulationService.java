package com.aquaruta.application.service;

import com.aquaruta.application.dto.ReportCreateDto;
import com.aquaruta.application.dto.ReportResponseDto;
import com.aquaruta.application.dto.SimulationRainDto;
import com.aquaruta.application.dto.SimulationReportBurstDto;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * Servicio para orquestar escenarios interactivos de simulación (Modo Demo).
 */
@Service
public class SimulationService {

    private static final Logger log = LoggerFactory.getLogger(SimulationService.class);
    private final Random random = new Random(42);

    private final WeatherGridService weatherGridService;
    private final WaterOutageService waterOutageService;
    private final boolean demoModeEnabled;

    public SimulationService(WeatherGridService weatherGridService,
                             WaterOutageService waterOutageService,
                             @Value("${aquaruta.simulation.demo-mode-enabled:true}") boolean demoModeEnabled) {
        this.weatherGridService = weatherGridService;
        this.waterOutageService = waterOutageService;
        this.demoModeEnabled = demoModeEnabled;
    }

    /**
     * Inyecta lluvia artificial en un cuadrante.
     */
    public void injectRain(SimulationRainDto dto) {
        ensureDemoModeEnabled();
        log.info("Simulación: Inyectando {} mm/h en cuadrante {}", dto.precipitationMmH(), dto.quadrantId());

        weatherGridService.updateCellPrecipitation(dto.quadrantId(), dto.precipitationMmH());
        weatherGridService.setSimulationActive(dto.precipitationMmH() > 0.0);
    }

    /**
     * Dispara una ráfaga de reportes ciudadanos en una vecindad para demostrar el consenso.
     */
    public List<ReportResponseDto> triggerReportBurst(SimulationReportBurstDto dto) {
        ensureDemoModeEnabled();
        log.info("Simulación: Disparando ráfaga de {} reportes tipo {} en ({}, {})",
                dto.count(), dto.reportType(), dto.centerLat(), dto.centerLon());

        List<ReportResponseDto> createdReports = new ArrayList<>();
        double radiusLatDeg = dto.radiusMeters() / 111320.0;
        double cosLat = Math.max(0.01, Math.cos(Math.toRadians(dto.centerLat())));
        double radiusLonDeg = radiusLatDeg / cosLat;

        for (int i = 1; i <= dto.count(); i++) {
            double angle = random.nextDouble() * 2 * Math.PI;
            double fraction = random.nextDouble();
            double lat = dto.centerLat() + (fraction * radiusLatDeg * Math.cos(angle));
            double lon = dto.centerLon() + (fraction * radiusLonDeg * Math.sin(angle));

            String desc = String.format("Reporte simulado #%d de %s en la zona", i, dto.reportType());
            ReportCreateDto createDto = new ReportCreateDto(dto.reportType(), desc, lat, lon);
            createdReports.add(waterOutageService.createReport(createDto));
        }

        return createdReports;
    }

    /**
     * Restablece el clima a seco (0 mm/h) en todos los cuadrantes.
     */
    public void resetWeather() {
        ensureDemoModeEnabled();
        weatherGridService.resetAllCells();
        log.info("Simulación: Clima restablecido a condiciones secas en Villahermosa.");
    }

    private void ensureDemoModeEnabled() {
        if (!demoModeEnabled) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "El modo simulación está deshabilitado");
        }
    }
}
