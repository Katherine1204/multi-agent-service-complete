package com.tao.rag;

import com.tao.cache.QueryResultCache;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Primary;
import org.springframework.jdbc.core.JdbcTemplate;

@Slf4j
@Configuration
public class ServiceAppVectorStoreConfig {

    @Resource
    private JdbcTemplate jdbcTemplate;

    @Bean
    @Primary
    public VectorStore serviceAppVectorStore(
            @Qualifier("ollamaEmbeddingModel") EmbeddingModel embeddingModel,
            QueryResultCache queryResultCache) {
        log.info("Initializing ObjectionCategoryPgVectorStore with pgvector backing store");
        return new ObjectionCategoryPgVectorStore(embeddingModel, jdbcTemplate, queryResultCache);
    }
}
