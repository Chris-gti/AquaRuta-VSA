package com.aquaruta.infrastructure.persistence.adapter;

import com.aquaruta.domain.model.WeatherCell;
import com.aquaruta.domain.repository.WeatherCellRepositoryPort;
import com.aquaruta.infrastructure.persistence.entity.WeatherCellEntity;
import com.aquaruta.infrastructure.persistence.repository.SpringDataWeatherCellRepository;
import org.locationtech.jts.geom.Envelope;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;

/**
 * Adaptador de persistencia para células meteorológicas en PostgreSQL/PostGIS.
 */
@Component
public class WeatherCellPersistenceAdapter implements WeatherCellRepositoryPort {

    private final SpringDataWeatherCellRepository cellRepository;

    public WeatherCellPersistenceAdapter(SpringDataWeatherCellRepository cellRepository) {
        this.cellRepository = cellRepository;
    }

    @Override
    public WeatherCell save(WeatherCell cell) {
        WeatherCellEntity entity = cellRepository.findById(cell.getId())
                .orElseThrow(() -> new IllegalArgumentException("Cuadrante meteorológico no encontrado: " + cell.getId()));
        entity.setPrecipitationMmH(cell.getPrecipitationMmH());
        entity.setLastUpdated(cell.getLastUpdated());
        return toDomain(cellRepository.save(entity));
    }

    @Override
    public List<WeatherCell> saveAll(List<WeatherCell> cells) {
        return cells.stream().map(this::save).toList();
    }

    @Override
    public Optional<WeatherCell> findById(String id) {
        return cellRepository.findById(id).map(this::toDomain);
    }

    @Override
    public List<WeatherCell> findAll() {
        return cellRepository.findAll().stream().map(this::toDomain).toList();
    }

    @Override
    public Optional<WeatherCell> findCellForCoordinate(double latitude, double longitude) {
        return cellRepository.findContainingCellNative(latitude, longitude).map(this::toDomain);
    }

    private WeatherCell toDomain(WeatherCellEntity e) {
        Double minLat = null;
        Double minLon = null;
        Double maxLat = null;
        Double maxLon = null;
        if (e.getGeom() != null) {
            Envelope env = e.getGeom().getEnvelopeInternal();
            minLat = env.getMinY();
            minLon = env.getMinX();
            maxLat = env.getMaxY();
            maxLon = env.getMaxX();
        }
        return new WeatherCell(
                e.getId(),
                e.getName(),
                e.getCenterLat(),
                e.getCenterLon(),
                e.getPrecipitationMmH(),
                e.getLastUpdated(),
                minLat,
                minLon,
                maxLat,
                maxLon
        );
    }
}
