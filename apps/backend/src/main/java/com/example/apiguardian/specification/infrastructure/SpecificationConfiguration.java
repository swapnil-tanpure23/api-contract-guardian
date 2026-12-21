package com.example.apiguardian.specification.infrastructure;

import com.example.apiguardian.specification.application.ArtifactStore;
import com.example.apiguardian.specification.domain.ContractParser;
import com.example.apiguardian.specification.domain.SourceLocator;
import com.example.apiguardian.specification.infrastructure.openapi.ParserLimits;
import com.example.apiguardian.specification.infrastructure.openapi.SwaggerContractParser;
import com.example.apiguardian.specification.infrastructure.openapi.YamlSourceLocator;
import com.example.apiguardian.specification.infrastructure.storage.FilesystemArtifactStore;
import java.nio.file.Path;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class SpecificationConfiguration {

    @Bean
    ContractParser contractParser(ParserLimits limits) {
        return new SwaggerContractParser(limits);
    }

    @Bean
    SourceLocator sourceLocator(ParserLimits limits) {
        return new YamlSourceLocator(limits);
    }

    @Bean
    ArtifactStore artifactStore(@Value("${guardian.artifacts.root}") String root) {
        return new FilesystemArtifactStore(Path.of(root));
    }
}
