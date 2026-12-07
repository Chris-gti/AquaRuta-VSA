-- ============================================================================
-- AQUARUTA VSA: Inicialización del contenedor PostgreSQL + PostGIS
-- Fuente única de verdad para tablas, índices y datos semilla:
-- src/main/resources/schema.sql (ejecutado por Spring Boot SQL Init al arrancar)
-- ============================================================================

CREATE EXTENSION IF NOT EXISTS postgis;
