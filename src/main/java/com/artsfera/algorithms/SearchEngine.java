package com.artsfera.algorithms;

import com.artsfera.model.Artwork;
import com.artsfera.model.User;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Поисковый движок для галереи рисунков и художников:
 * 1) Префиксное дерево (Trie) — автодополнение поисковых запросов за O(L)
 * 2) Инвертированный индекс токенов (названия, теги, категории, имена авторов)
 * 3) Расстояние редактирования Левенштейна (динамическое программирование O(n*m)) —
 *    нечёткий поиск с устойчивостью к опечаткам на русском и английском языках.
 */
public final class SearchEngine {

    private static final Locale RU = Locale.forLanguageTag("ru");

    private static final class TrieNode {
        final Map<Character, TrieNode> children = new HashMap<>();
        boolean isEndOfWord;
        String displayTerm;
    }

    private final TrieNode root = new TrieNode();
    private final Map<String, Set<String>> invertedIndex = new HashMap<>();

    public SearchEngine() {
    }

    /**
     * Индексация всех рисунков и их авторов в префиксное дерево (Trie) и инвертированный индекс.
     */
    public void rebuildIndex(List<Artwork> artworks, Map<String, User> usersById) {
        root.children.clear();
        invertedIndex.clear();

        for (Artwork art : artworks) {
            insertPhraseIntoTrie(art.getTitle());
            insertPhraseIntoTrie(art.getCategory());
            for (String tag : art.getTags()) {
                insertPhraseIntoTrie(tag);
            }
            User artist = usersById.get(art.getArtistId());
            if (artist != null) {
                insertPhraseIntoTrie(artist.getName());
            }

            Set<String> tokens = extractArtworkTokens(art, artist);
            for (String token : tokens) {
                invertedIndex.computeIfAbsent(token, k -> new LinkedHashSet<>()).add(art.getId());
                insertWordIntoTrie(token, token);
            }
        }
    }

    private void insertPhraseIntoTrie(String phrase) {
        if (phrase == null || phrase.isBlank()) return;
        String trimmed = phrase.trim();
        insertWordIntoTrie(trimmed.toLowerCase(RU), trimmed);
        for (String word : tokenize(trimmed)) {
            if (word.length() >= 3) {
                insertWordIntoTrie(word, trimmed);
            }
        }
    }

    private void insertWordIntoTrie(String normalizedKey, String display) {
        TrieNode node = root;
        for (int i = 0; i < normalizedKey.length(); i++) {
            char ch = normalizedKey.charAt(i);
            node = node.children.computeIfAbsent(ch, k -> new TrieNode());
        }
        node.isEndOfWord = true;
        if (node.displayTerm == null) {
            node.displayTerm = display;
        }
    }

    /**
     * Автодополнение по префиксу с обходом поддерева Trie в глубину (DFS).
     */
    public List<String> suggest(String prefix, int limit) {
        if (prefix == null || prefix.isBlank() || limit <= 0) {
            return Collections.emptyList();
        }
        String norm = prefix.trim().toLowerCase(RU);
        TrieNode node = root;
        for (int i = 0; i < norm.length(); i++) {
            node = node.children.get(norm.charAt(i));
            if (node == null) {
                return Collections.emptyList();
            }
        }
        Set<String> suggestions = new LinkedHashSet<>();
        collectSuggestions(node, suggestions, limit);
        return new ArrayList<>(suggestions);
    }

    private void collectSuggestions(TrieNode node, Set<String> out, int limit) {
        if (out.size() >= limit) return;
        if (node.isEndOfWord && node.displayTerm != null) {
            out.add(node.displayTerm);
        }
        for (TrieNode child : node.children.values()) {
            if (out.size() >= limit) break;
            collectSuggestions(child, out, limit);
        }
    }

    /**
     * Поиск работ с ранжированием релевантности (точное вхождение, префиксное совпадение
     * через инвертированный индекс и нечёткое совпадение по расстоянию Левенштейна).
     */
    public List<Artwork> search(String query, List<Artwork> candidates, Map<String, User> usersById) {
        if (query == null || query.isBlank()) {
            return new ArrayList<>(candidates);
        }
        List<String> queryTokens = tokenize(query);
        if (queryTokens.isEmpty()) {
            return new ArrayList<>(candidates);
        }

        String normalizedQuery = query.trim().toLowerCase(RU);
        record ScoredArtwork(Artwork artwork, int score) {}
        List<ScoredArtwork> matches = new ArrayList<>();

        for (Artwork art : candidates) {
            User artist = usersById.get(art.getArtistId());
            int score = scoreArtworkRelevance(art, artist, normalizedQuery, queryTokens);
            if (score > 0) {
                matches.add(new ScoredArtwork(art, score));
            }
        }

        matches.sort((a, b) -> Integer.compare(b.score(), a.score()));
        List<Artwork> result = new ArrayList<>(matches.size());
        for (ScoredArtwork sa : matches) {
            result.add(sa.artwork());
        }
        return result;
    }

    private int scoreArtworkRelevance(Artwork art, User artist, String fullQuery, List<String> queryTokens) {
        String title = safeLower(art.getTitle());
        String desc = safeLower(art.getDescription());
        String cat = safeLower(art.getCategory());
        String tech = safeLower(art.getTechnique());
        String artistName = artist != null ? safeLower(artist.getName()) : "";

        int score = 0;
        if (title.contains(fullQuery)) score += 100;
        if (artistName.contains(fullQuery)) score += 85;
        if (cat.contains(fullQuery)) score += 60;
        if (tech.contains(fullQuery)) score += 50;
        if (desc.contains(fullQuery)) score += 35;

        Set<String> docTokens = extractArtworkTokens(art, artist);
        int matchedTokens = 0;

        for (String qt : queryTokens) {
            int bestForToken = 0;
            for (String dt : docTokens) {
                if (dt.equals(qt)) {
                    bestForToken = Math.max(bestForToken, 50);
                } else if (dt.startsWith(qt) || qt.startsWith(dt)) {
                    bestForToken = Math.max(bestForToken, 35);
                } else if (qt.length() >= 4 && dt.length() >= 4) {
                    int maxAllowedDist = qt.length() >= 7 ? 2 : 1;
                    int dist = levenshteinDistance(qt, dt, maxAllowedDist);
                    if (dist <= maxAllowedDist) {
                        bestForToken = Math.max(bestForToken, 25 - dist * 8);
                    }
                }
            }
            if (bestForToken > 0) {
                matchedTokens++;
                score += bestForToken;
            }
        }

        if (score == 0 || (queryTokens.size() > 1 && matchedTokens == 0)) {
            return 0;
        }
        return score;
    }

    /**
     * Алгоритм Вагнера — Фишера (расстояние Левенштейна) с использованием O(min(n, m)) памяти
     * и ранним отсечением по порогу maxThreshold.
     */
    public static int levenshteinDistance(String a, String b, int maxThreshold) {
        int n = a.length();
        int m = b.length();
        if (Math.abs(n - m) > maxThreshold) {
            return maxThreshold + 1;
        }
        if (n == 0) return m;
        if (m == 0) return n;

        int[] prev = new int[m + 1];
        int[] curr = new int[m + 1];
        for (int j = 0; j <= m; j++) {
            prev[j] = j;
        }

        for (int i = 1; i <= n; i++) {
            curr[0] = i;
            int minInRow = curr[0];
            char ca = a.charAt(i - 1);
            for (int j = 1; j <= m; j++) {
                int cost = (ca == b.charAt(j - 1)) ? 0 : 1;
                curr[j] = Math.min(
                        Math.min(curr[j - 1] + 1, prev[j] + 1),
                        prev[j - 1] + cost
                );
                if (curr[j] < minInRow) {
                    minInRow = curr[j];
                }
            }
            if (minInRow > maxThreshold) {
                return maxThreshold + 1;
            }
            int[] tmp = prev;
            prev = curr;
            curr = tmp;
        }
        return prev[m];
    }

    public static Set<String> extractArtworkTokens(Artwork art, User artist) {
        Set<String> tokens = new LinkedHashSet<>();
        tokens.addAll(tokenize(art.getTitle()));
        tokens.addAll(tokenize(art.getCategory()));
        tokens.addAll(tokenize(art.getTechnique()));
        tokens.addAll(tokenize(art.getDescription()));
        for (String tag : art.getTags()) {
            tokens.addAll(tokenize(tag));
        }
        if (artist != null) {
            tokens.addAll(tokenize(artist.getName()));
            tokens.addAll(tokenize(artist.getSpecialization()));
            tokens.addAll(tokenize(artist.getCity()));
        }
        return tokens;
    }

    public static List<String> tokenize(String text) {
        if (text == null || text.isBlank()) return Collections.emptyList();
        String lower = text.toLowerCase(RU);
        List<String> out = new ArrayList<>();
        StringBuilder word = new StringBuilder();
        for (int i = 0; i < lower.length(); i++) {
            char c = lower.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                word.append(c);
            } else if (!word.isEmpty()) {
                if (word.length() >= 2) out.add(word.toString());
                word.setLength(0);
            }
        }
        if (word.length() >= 2) {
            out.add(word.toString());
        }
        return out;
    }

    private static String safeLower(String s) {
        return s == null ? "" : s.toLowerCase(RU);
    }
}
