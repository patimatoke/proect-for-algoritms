package com.artsfera.algorithms;

import com.artsfera.model.Artwork;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Классический устойчивый алгоритм сортировки слиянием (MergeSort, O(n log n))
 * с настраиваемыми компараторами для ранжирования каталога рисунков.
 */
public final class ArtworkSorter {

    private ArtworkSorter() {
    }

    public static List<Artwork> sortArtworks(List<Artwork> items, String sortBy) {
        Comparator<Artwork> comparator = buildComparator(sortBy);
        return mergeSort(items, comparator);
    }

    /**
     * Универсальная реализация сортировки слиянием (Merge Sort) со сложностью O(n log n)
     * в худшем, среднем и лучшем случаях.
     */
    public static <T> List<T> mergeSort(List<T> input, Comparator<T> comparator) {
        if (input == null || input.size() <= 1) {
            return input == null ? new ArrayList<>() : new ArrayList<>(input);
        }
        int mid = input.size() / 2;
        List<T> left = mergeSort(input.subList(0, mid), comparator);
        List<T> right = mergeSort(input.subList(mid, input.size()), comparator);
        return merge(left, right, comparator);
    }

    private static <T> List<T> merge(List<T> left, List<T> right, Comparator<T> comparator) {
        List<T> merged = new ArrayList<>(left.size() + right.size());
        int i = 0;
        int j = 0;
        while (i < left.size() && j < right.size()) {
            if (comparator.compare(left.get(i), right.get(j)) <= 0) {
                merged.add(left.get(i++));
            } else {
                merged.add(right.get(j++));
            }
        }
        while (i < left.size()) {
            merged.add(left.get(i++));
        }
        while (j < right.size()) {
            merged.add(right.get(j++));
        }
        return merged;
    }

    private static Comparator<Artwork> buildComparator(String sortBy) {
        String mode = sortBy == null ? "recommended" : sortBy.trim().toLowerCase();
        return switch (mode) {
            case "newest" -> Comparator.comparingLong(Artwork::getCreatedAt).reversed();
            case "popular" -> Comparator.comparingDouble(ArtworkSorter::popularityScore).reversed();
            case "price_asc" -> Comparator
                    .comparing((Artwork a) -> !a.isForSale() || a.getPrice() <= 0)
                    .thenComparingLong(Artwork::getPrice);
            case "price_desc" -> Comparator
                    .comparing((Artwork a) -> !a.isForSale() || a.getPrice() <= 0)
                    .thenComparing(Comparator.comparingLong(Artwork::getPrice).reversed());
            default -> Comparator.comparingDouble(ArtworkSorter::recommendedScore).reversed();
        };
    }

    public static double popularityScore(Artwork a) {
        return a.getLikedByUserIds().size() * 12.0 + a.getViews() * 0.25;
    }

    /**
     * Комплексный рейтинг рекомендаций с учётом вовлечённости (лайки + просмотры)
     * и временного затухания (свежие публикации получают бонус).
     */
    public static double recommendedScore(Artwork a) {
        double engagement = popularityScore(a);
        double ageHours = Math.max(1.0, (System.currentTimeMillis() - a.getCreatedAt()) / 3_600_000.0);
        double freshnessBonus = 60.0 / Math.pow(ageHours + 2.0, 0.35);
        double saleBonus = (a.isForSale() && !a.isSold()) ? 8.0 : 0.0;
        return engagement + freshnessBonus + saleBonus;
    }
}
