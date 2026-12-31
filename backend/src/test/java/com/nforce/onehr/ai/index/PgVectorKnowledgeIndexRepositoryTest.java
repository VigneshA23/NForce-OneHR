package com.nforce.onehr.ai.index;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.nforce.onehr.ai.contract.AudienceBucket;
import com.nforce.onehr.ai.contract.KnowledgeChunk;
import com.nforce.onehr.ai.contract.KnowledgeType;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.jdbc.core.JdbcTemplate;

import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.contains;
import static org.mockito.ArgumentMatchers.startsWith;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.mockingDetails;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** The SQL itself needs pgvector, so this covers what is sent and in which order. */
class PgVectorKnowledgeIndexRepositoryTest {

    private final JdbcTemplate jdbc = mock(JdbcTemplate.class);
    private final PgVectorKnowledgeIndexRepository repository =
            new PgVectorKnowledgeIndexRepository(jdbc, new ObjectMapper());

    @Test
    @DisplayName("a large knowledge base is saved in a few dozen round trips, not one per row")
    void savesInBatches() {
        when(jdbc.update(contains("DELETE FROM ai_knowledge_chunk"), any(Object[].class))).thenReturn(3);
        List<KnowledgeChunk> chunks = IntStream.range(0, 400)
                .mapToObj(i -> chunk("unit." + i, EnumSet.allOf(AudienceBucket.class))).toList();

        int removed = repository.replaceSources(List.of("yaml:", "help_content:"), chunks);

        assertThat(removed).isEqualTo(6);
        // One lock, two deletes, 8 batches of chunks and 32 of audiences.
        assertThat(mockingDetails(jdbc).getInvocations()).hasSizeLessThan(50);
        InOrder order = inOrder(jdbc);
        order.verify(jdbc).execute(startsWith("LOCK TABLE"));
        order.verify(jdbc, org.mockito.Mockito.times(2)).update(contains("DELETE"), any(Object[].class));
        order.verify(jdbc, org.mockito.Mockito.times(8)).batchUpdate(contains("INTO ai_knowledge_chunk\n"), anyList());
        order.verify(jdbc, org.mockito.Mockito.times(32)).batchUpdate(contains("ai_knowledge_chunk_audience"), anyList());
    }

    @Test
    @DisplayName("a unit nobody could read is refused before anything is deleted")
    void refusesMissingAudienceFirst() {
        assertThatThrownBy(() -> repository.replaceSources(List.of("yaml:"), List.of(chunk("unit", Set.of()))))
                .isInstanceOf(IllegalArgumentException.class);

        verifyNoInteractions(jdbc);
    }

    private static KnowledgeChunk chunk(String id, Set<AudienceBucket> audiences) {
        return KnowledgeChunk.builder().knowledgeId(id).chunkOrdinal(0).type(KnowledgeType.ACTION)
                .sourceRef("yaml:x").version(1).contentHash("h").title("t").body("b")
                .embedding(new float[]{0.5f}).audiences(audiences).build();
    }
}
