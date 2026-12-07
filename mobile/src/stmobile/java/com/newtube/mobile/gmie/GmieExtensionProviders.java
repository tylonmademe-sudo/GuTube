package com.newtube.mobile.gmie;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import com.newtube.mobile.gmie.MusicCandidateGenerator.CandidateItem;
import com.newtube.mobile.gmie.MusicRecommendationRanker.RankedCandidate;

import java.util.Collections;
import java.util.List;

/**
 * Optional, zero-external-dependency extension interfaces for future model-assisted
 * metadata enrichment, semantic retrieval, and explanations.
 *
 * <p>GMIE 3.2 operates completely deterministically on-device using the default
 * implementations below without requiring Gemini API or any network LLM service.
 */
public final class GmieExtensionProviders {
    private GmieExtensionProviders() {
    }

    public interface MusicMetadataEnricher {
        @NonNull
        List<String> extractAdditionalStyleTags(@NonNull CandidateItem item);
    }

    public interface RelatedArtistProvider {
        @NonNull
        List<String> findRelatedArtistNames(@NonNull String artistName, int limit);
    }

    public interface SemanticCandidateProvider {
        @NonNull
        List<CandidateItem> retrieveSemanticCandidates(@NonNull RecommendationContext context, int limit);
    }

    public interface RecommendationExplanationProvider {
        @Nullable
        String formatUserExplanation(@NonNull RankedCandidate candidate, @NonNull RecommendationContext context);
    }

    public static final MusicMetadataEnricher DEFAULT_METADATA_ENRICHER =
            item -> Collections.emptyList();

    public static final RelatedArtistProvider DEFAULT_RELATED_ARTIST_PROVIDER =
            (artistName, limit) -> Collections.emptyList();

    public static final SemanticCandidateProvider DEFAULT_SEMANTIC_PROVIDER =
            (context, limit) -> Collections.emptyList();

    public static final RecommendationExplanationProvider DEFAULT_EXPLANATION_PROVIDER =
            (candidate, context) -> candidate.explanationJson;
}
