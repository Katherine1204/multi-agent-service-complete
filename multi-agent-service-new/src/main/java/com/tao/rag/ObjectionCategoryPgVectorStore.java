package com.tao.rag;

import com.tao.cache.QueryResultCache;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.vectorstore.SearchRequest;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.ai.vectorstore.filter.Filter;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Read-only pgvector store for objection category retrieval.
 */
@Slf4j
@RequiredArgsConstructor
public class ObjectionCategoryPgVectorStore implements VectorStore {

    static final String CACHE_NAME = "objection-category-vector-search";
    private static final String TABLE_NAME = "objection_category_embedding";

    private final EmbeddingModel embeddingModel;
    private final JdbcTemplate jdbcTemplate;
    private final QueryResultCache queryResultCache;

    @Override
    public void add(List<Document> documents) {
        log.warn("ObjectionCategoryPgVectorStore.add() is not implemented, ignored {} documents", documents.size());
    }

    @Override
    public void delete(List<String> idList) {
        if (idList == null || idList.isEmpty()) {
            return;
        }
        int total = 0;
        for (String code : idList) {
            total += jdbcTemplate.update("DELETE FROM " + TABLE_NAME + " WHERE code = ?", code);
        }
        log.info("ObjectionCategoryPgVectorStore.delete(List<String>) deleted {} rows", total);
    }

    @Override
    public void delete(Filter.Expression filterExpression) {
        log.warn("ObjectionCategoryPgVectorStore.delete(Filter.Expression) is not implemented: {}", filterExpression);
    }

    @Override
    public List<Document> similaritySearch(String query) {
        SearchRequest request = SearchRequest.builder().query(query).build();
        return similaritySearch(request);
    }

    @Override
    public List<Document> similaritySearch(SearchRequest request) {
        String query = request.getQuery();
        if (query == null || query.isBlank()) {
            return List.of();
        }

        int topK = request.getTopK() > 0 ? request.getTopK() : SearchRequest.DEFAULT_TOP_K;
        List<Document> cached = queryResultCache.get(
                CACHE_NAME,
                topK + "\u001f" + query,
                () -> List.copyOf(doSimilaritySearch(query, topK))
        );
        return new ArrayList<>(cached);
    }

    private List<Document> doSimilaritySearch(String query, int topK) {
        float[] embedding = embeddingModel.embed(query);
        String embeddingLiteral = toPgVectorLiteral(embedding);

        String sql = """
                  SELECT
                      code,
                      big_code,
                      big_name,
                      small_code,
                      small_title,
                      embedding <-> ?::vector AS distance
                  FROM %s
                  ORDER BY embedding <-> ?::vector
                  LIMIT ?
                  """.formatted(TABLE_NAME);

        log.debug("Vector similarity search query='{}', topK={}", query, topK);

        return jdbcTemplate.query(
                sql,
                ps -> {
                    ps.setString(1, embeddingLiteral);
                    ps.setString(2, embeddingLiteral);
                    ps.setInt(3, topK);
                },
                (rs, rowNum) -> {
                    String content = """
                              code: %s
                              big_code: %s
                              big_name: %s
                              small_code: %s
                              small_title: %s
                              """.formatted(
                            rs.getString("code"),
                            rs.getString("big_code"),
                            rs.getString("big_name"),
                            rs.getString("small_code"),
                            rs.getString("small_title")
                    );

                    Map<String, Object> metadata = new HashMap<>();
                    metadata.put("code", rs.getString("code"));
                    metadata.put("big_code", rs.getString("big_code"));
                    metadata.put("big_name", rs.getString("big_name"));
                    metadata.put("small_code", rs.getString("small_code"));
                    metadata.put("distance", rs.getDouble("distance"));
                    return new Document(content, metadata);
                }
        );
    }

    private static String toPgVectorLiteral(float[] vec) {
        StringBuilder sb = new StringBuilder();
        sb.append('[');
        for (int index = 0; index < vec.length; index++) {
            if (index > 0) {
                sb.append(',');
            }
            sb.append(String.format(Locale.US, "%.6f", vec[index]));
        }
        sb.append(']');
        return sb.toString();
    }
}
