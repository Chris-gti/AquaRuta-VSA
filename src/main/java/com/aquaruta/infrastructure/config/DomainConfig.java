package com.aquaruta.infrastructure.config;

import com.aquaruta.domain.strategy.RiskStrategyFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Expone los componentes puros del dominio como beans de Spring
 * manteniendo el núcleo de dominio libre de anotaciones del framework.
 */
@Configuration
public class DomainConfig {

    @Bean
    public RiskStrategyFactory riskStrategyFactory() {
        return new RiskStrategyFactory();
    }
}
