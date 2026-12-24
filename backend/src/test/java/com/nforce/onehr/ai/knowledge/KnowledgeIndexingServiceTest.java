package com.nforce.onehr.ai.knowledge;

import com.nforce.onehr.ai.contract.AudienceBucket;
import com.nforce.onehr.ai.contract.EmbeddingProvider;
import com.nforce.onehr.ai.contract.KnowledgeChunk;
import com.nforce.onehr.ai.contract.KnowledgeDocument;
import com.nforce.onehr.ai.contract.KnowledgeIndexRepository;
import com.nforce.onehr.ai.contract.KnowledgeType;
import com.nforce.onehr.ai.exception.AiProviderException;
import com.nforce.onehr.ai.navigation.PageRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Captor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.util.List;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class KnowledgeIndexingServiceTest {

    @Mock private EmbeddingProvider embeddings;
    @Mock private KnowledgeIndexRepository index;
    @Mock private PageRegistry pages;
    @Captor private ArgumentCaptor<List<KnowledgeChunk>> written;

    private KnowledgeIndexingService service;

    @BeforeEach
    void setUp() {
        service = new KnowledgeIndexingService(
                List.of(source("yaml:", "action.one"), source("help_content:", "help.two")),
                new KnowledgeSchemaValidator(pages), new KnowledgeChunker(), embeddings, index);
        when(embeddings.dimensions()).thenReturn(KnowledgeIndexRepository.EMBEDDING_DIMENSIONS);
    }

    @Test
    @DisplayName("every source is swapped in one call, so a failed save cannot leave an empty index")
    void replacesAllSourcesTogether() {
        when(embeddings.embedBatch(any())).thenReturn(List.of(new float[]{1f}, new float[]{2f}));
        when(index.replaceSources(any(), any())).thenReturn(7);

        KnowledgeIndexingService.IndexingReport report = service.reindex();

        verify(index).replaceSources(eq(List.of("yaml:", "help_content:")), written.capture());
        assertThat(written.getValue()).extracting(KnowledgeChunk::getKnowledgeId)
                .containsExactly("action.one", "help.two");
        assertThat(written.getValue()).allSatisfy(c -> assertThat(c.getEmbedding()).isNotNull());
        assertThat(report.getRemoved()).isEqualTo(7);
        assertThat(report.getChunks()).isEqualTo(2);
    }

    @Test
    @DisplayName("the existing index is not touched when the provider fails")
    void providerFailureKeepsTheIndex() {
        when(embeddings.embedBatch(any())).thenThrow(new AiProviderException("mistral", "down", true));

        assertThatThrownBy(service::reindex).isInstanceOf(AiProviderException.class);

        verifyNoInteractions(index);
    }

    private static KnowledgeSource source(String prefix, String knowledgeId) {
        return new KnowledgeSource() {
            @Override public String name() { return prefix; }
            @Override public String sourceRefPrefix() { return prefix; }
            @Override public List<KnowledgeDocument> load() {
                return List.of(KnowledgeDocument.builder()
                        .knowledgeId(knowledgeId).type(KnowledgeType.ACTION).version(1)
                        .audiences(Set.of(AudienceBucket.EMPLOYEE)).sourceRef(prefix + "x")
                        .title("Title").body("A body that is comfortably longer than the forty character minimum.")
                        .build());
            }
        };
    }
}
