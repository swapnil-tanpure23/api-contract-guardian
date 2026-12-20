package com.example.apiguardian.analysis.infrastructure;

import com.example.apiguardian.analysis.domain.ContractAnalyzer;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class AnalysisConfiguration {

    @Bean
    ContractAnalyzer contractAnalyzer() {
        return ContractAnalyzer.withBuiltInRules();
    }
}
