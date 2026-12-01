package com.artsfera.algorithms;

import com.artsfera.model.Artwork;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Рекомендательный алгоритм «Похожие рисунки» на основе коэффициента Жаккара
 * (Jaccard Similarity = |A ∩ B| / |A ∪ B|), категории, техники и ценовой близости.
 */
public final class RecommendationEngine {

    private static final Locale RU = Locale.forLanguageTag("ru");

    private RecommendationEngine() {
    }

    public static List<Artwork> findSimilar(Artwork target, List<Artwork> allArtworks, int limit) {
        if (target == null || allArtworks == null || limit <= 0) {
            return List.of();
        }
        Set<String> targetFeatures = extractFeatureSet(target);
        record Candidate(Artwork artwork, double score) {}
        List<Candidate> scored = new ArrayList<>();

        for (Artwork other : allArtworks) {
            if (other.getId().equals(target.getId())) continue;
            double sim = similarityScore(target, targetFeatures, other);
            scored.add(new Candidate(other, sim));
        }

        scored = ArtworkSorter.mergeSort(scored, (a, b) -> Double.compare(b.score(), a.score()));
        List<Artwork> top = new ArrayList<>(Math.min(limit, scored.size()));
        for (int i = 0; i < Math.min(limit, scored.size()); i++) {
            top.add(scored.get(i).artwork());
        }
        return top;
    }

    public static double jaccardSimilarity(Set<String> a, Set<String> b) {
        if (a.isEmpty() && b.isEmpty()) return 0.0;
        int intersection = 0;
        for (String item : a) {
            if (b.contains(item)) {
                intersection++;
            }
        }
        int union = a.size() + b.size() - intersection;
        return union == 0 ? 0.0 : (double) intersection / union;
    }

    private static double similarityScore(Artwork target, Set<String> targetFeatures, Artwork candidate) {
        Set<String> candidateFeatures = extractFeatureSet(candidate);
        double jaccard = jaccardSimilarity(targetFeatures, candidateFeatures); // [0..1]
        double categoryMatch = safeEquals(target.getCategory(), candidate.getCategory()) ? 0.35 : 0.0;
        double sameArtist = safeEquals(target.getArtistId(), candidate.getArtistId()) ? 0.15 : 0.0;

        double priceCloseness = 0.0;
        if (target.getPrice() > 0 && candidate.getPrice() > 0) {
            double diffRatio = Math.abs(target.getPrice() - candidate.getPrice())
                    / (double) Math.max(target.getPrice(), candidate.getPrice());
            priceCloseness = Math.max(0.0, 1.0 - diffRatio) * 0.15;
        }
        return jaccard * 0.65 + categoryMatch + sameArtist + priceCloseness;
    }

    private static Set<String> extractFeatureSet(Artwork art) {
        Set<String> features = new LinkedHashSet<>();
        for (String tag : art.getTags()) {
            features.add("tag:" + tag.trim().toLowerCase(RU));
        }
        features.addAll(SearchEngine.tokenize(art.getTitle()));
        features.addAll(SearchEngine.tokenize(art.getTechnique()));
        if (art.getCategory() != null && !art.getCategory().isBlank()) {
            features.add("cat:" + art.getCategory().trim().toLowerCase(RU));
        }
        return features;
    }

    private static boolean safeEquals(String a, String b) {
        return a != null && b != null && a.trim().equalsIgnoreCase(b.trim());
    }
}
