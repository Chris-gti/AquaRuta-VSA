package com.aquaruta.application.service;

import com.aquaruta.application.dto.WeatherCellDto;
import com.aquaruta.domain.model.WeatherCell;
import com.aquaruta.domain.repository.WeatherCellRepositoryPort;
import com.aquaruta.infrastructure.external.weather.OpenMeteoClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Servicio de monitoreo meteorológico por cuadrantes sobre el polígono céntrico.
 */
@Service
public class WeatherGridService {

    private static final Logger log = LoggerFactory.getLogger(WeatherGridService.class);

    private final WeatherCellRepositoryPort weatherCellRepository;
    private final OpenMeteoClient openMeteoClient;
    private final AtomicBoolean simulationActive = new AtomicBoolean(false);

    public WeatherGridService(WeatherCellRepositoryPort weatherCellRepository,
                              OpenMeteoClient openMeteoClient) {
        this.weatherCellRepository = weatherCellRepository;
        this.openMeteoClient = openMeteoClient;
    }

    /**
     * Consulta automática periódica cada 30 minutos a Open-Meteo.
     * Se omite mientras el modo simulación hidrológica esté activo para no sobrescribir escenarios demo.
     */
    @Scheduled(fixedRate = 1800000, initialDelay = 10000)
    public void syncWeatherGrid() {
        if (simulationActive.get()) {
            log.info("Sincronización automática con Open-Meteo omitida porque el modo simulación está activo.");
            return;
        }
        log.info("Sincronizando cuadrícula meteorológica desde Open-Meteo...");
        List<WeatherCell> cells = weatherCellRepository.findAll();

        for (WeatherCell cell : cells) {
            double currentRain = openMeteoClient.fetchCurrentPrecipitationMmH(cell.getCenterLat(), cell.getCenterLon());
            cell.setPrecipitationMmH(currentRain);
            weatherCellRepository.save(cell);
        }
    }

    public List<WeatherCellDto> getAllCells() {
        return weatherCellRepository.findAll().stream()
                .map(c -> new WeatherCellDto(
                        c.getId(), c.getName(), c.getCenterLat(), c.getCenterLon(),
                        c.getPrecipitationMmH(), c.getLastUpdated(),
                        c.getMinLat(), c.getMinLon(), c.getMaxLat(), c.getMaxLon()))
                .toList();
    }

    public void updateCellPrecipitation(String cellId, double precipitationMmH) {
        WeatherCell cell = weatherCellRepository.findById(cellId)
                .orElseThrow(() -> new IllegalArgumentException("Cuadrante meteorológico no encontrado: " + cellId));
        cell.setPrecipitationMmH(precipitationMmH);
        weatherCellRepository.save(cell);
        log.info("Precipitación de {} actualizada a {} mm/h", cell.getName(), precipitationMmH);
    }

    public void resetAllCells() {
        List<WeatherCell> cells = weatherCellRepository.findAll();
        for (WeatherCell cell : cells) {
            cell.setPrecipitationMmH(0.0);
            weatherCellRepository.save(cell);
        }
        simulationActive.set(false);
    }

    public void setSimulationActive(boolean active) {
        this.simulationActive.set(active);
    }

    public boolean isSimulationActive() {
        return simulationActive.get();
    }
}
