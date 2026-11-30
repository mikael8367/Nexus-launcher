package br.com.nexuslauncher.data;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/** Pure-Java filters for Mojang version-manifest entries. */
public final class VersionCatalogFilter {
    /** Stable UI buckets. Unrecognized manifest types are deliberately retained as OTHER. */
    public enum Category {
        ALL,
        RELEASE,
        SNAPSHOT,
        BETA,
        ALPHA,
        OTHER
    }

    private VersionCatalogFilter() {
    }

    /**
     * Classifies official and legacy Mojang type values without discarding unknown future types.
     * Comparison is case-insensitive and ignores surrounding whitespace.
     */
    public static Category categoryOf(String type) {
        String normalized = normalize(type);
        if ("release".equals(normalized)) return Category.RELEASE;
        if ("snapshot".equals(normalized)) return Category.SNAPSHOT;
        if ("beta".equals(normalized) || "old_beta".equals(normalized)) return Category.BETA;
        if ("alpha".equals(normalized) || "old_alpha".equals(normalized)) return Category.ALPHA;
        return Category.OTHER;
    }

    /**
     * Filters in the source manifest's original order. Search matches the version ID, raw type,
     * or release timestamp, case-insensitively. Entries with no usable ID cannot be selected and
     * are omitted, matching the existing picker behavior. Null entries are safely ignored.
     *
     * <p>The returned list is an immutable view of a new list. This method never changes the
     * catalog or the caller's selected version; selection should remain stored independently of
     * whichever category/search is currently visible.</p>
     */
    public static List<VersionEntry> filter(List<VersionEntry> versions, Category category,
            String searchQuery) {
        if (versions == null || versions.isEmpty()) return Collections.emptyList();
        Category requestedCategory = category == null ? Category.ALL : category;
        String query = normalize(searchQuery);
        List<VersionEntry> result = new ArrayList<VersionEntry>();
        for (VersionEntry version : versions) {
            if (version == null || version.id.trim().length() == 0) continue;
            if (requestedCategory != Category.ALL && categoryOf(version.type) != requestedCategory) continue;
            if (!query.isEmpty() && !matches(version, query)) continue;
            result.add(version);
        }
        return Collections.unmodifiableList(result);
    }

    /** Find a saved selection in the complete catalog, never in a currently filtered subset. */
    public static VersionEntry findById(List<VersionEntry> versions, String id) {
        if (versions == null || id == null || id.length() == 0) return null;
        for (VersionEntry version : versions) {
            if (version != null && id.equals(version.id)) return version;
        }
        return null;
    }

    private static boolean matches(VersionEntry version, String normalizedQuery) {
        return normalize(version.id).contains(normalizedQuery)
                || normalize(version.type).contains(normalizedQuery)
                || normalize(version.releaseTime).contains(normalizedQuery);
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toLowerCase(Locale.ROOT);
    }
}
