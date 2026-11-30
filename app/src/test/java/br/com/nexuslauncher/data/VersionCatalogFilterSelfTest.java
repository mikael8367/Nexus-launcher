package br.com.nexuslauncher.data;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

/** Host-side regression tests for Minecraft version category and search filtering. */
public final class VersionCatalogFilterSelfTest {
    private VersionCatalogFilterSelfTest() {
    }

    public static void main(String[] args) {
        classifiesOfficialLegacyAndUnknownTypes();
        keepsManifestOrderAndEveryCategory();
        combinesCategoryAndCaseInsensitiveSearch();
        searchIncludesTypeAndReleaseTime();
        filteringDoesNotLoseOrChangeSavedSelection();
        handlesEmptyAndMalformedListsAndReturnsImmutableResults();
    }

    private static final VersionEntry RELEASE = version("1.21.1", "release", "2024-08-08T00:00:00Z");
    private static final VersionEntry SNAPSHOT = version("24w33a", "snapshot", "2024-08-14T00:00:00Z");
    private static final VersionEntry BETA = version("b1.7.3", "old_beta", "2011-07-08T00:00:00Z");
    private static final VersionEntry ALPHA = version("a1.2.6", "old_alpha", "2010-09-10T00:00:00Z");
    private static final VersionEntry FUTURE = version("future-1", "experimental_channel", "2025-01-01T00:00:00Z");

    private static void classifiesOfficialLegacyAndUnknownTypes() {
        check(VersionCatalogFilter.categoryOf("release") == VersionCatalogFilter.Category.RELEASE,
                "release mapping failed");
        check(VersionCatalogFilter.categoryOf(" SNAPSHOT ") == VersionCatalogFilter.Category.SNAPSHOT,
                "snapshot mapping should ignore case and whitespace");
        check(VersionCatalogFilter.categoryOf("old_beta") == VersionCatalogFilter.Category.BETA,
                "legacy beta mapping failed");
        check(VersionCatalogFilter.categoryOf("beta") == VersionCatalogFilter.Category.BETA,
                "beta alias mapping failed");
        check(VersionCatalogFilter.categoryOf("old_alpha") == VersionCatalogFilter.Category.ALPHA,
                "legacy alpha mapping failed");
        check(VersionCatalogFilter.categoryOf("alpha") == VersionCatalogFilter.Category.ALPHA,
                "alpha alias mapping failed");
        check(VersionCatalogFilter.categoryOf("experimental_channel") == VersionCatalogFilter.Category.OTHER,
                "unknown manifest types must remain categorized as OTHER");
        check(VersionCatalogFilter.categoryOf(null) == VersionCatalogFilter.Category.OTHER,
                "missing type must safely map to OTHER");
    }

    private static void keepsManifestOrderAndEveryCategory() {
        List<VersionEntry> catalog = catalog();
        List<VersionEntry> all = VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.ALL, "");
        check(all.size() == 5, "ALL must retain recognized and future categories");
        for (int i = 0; i < catalog.size(); i++) {
            check(all.get(i) == catalog.get(i), "filter changed manifest ordering or entry identity");
        }
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.RELEASE, null))
                .equals(Collections.singletonList("1.21.1")), "release filter mismatch");
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.SNAPSHOT, null))
                .equals(Collections.singletonList("24w33a")), "snapshot filter mismatch");
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.BETA, null))
                .equals(Collections.singletonList("b1.7.3")), "beta filter mismatch");
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.ALPHA, null))
                .equals(Collections.singletonList("a1.2.6")), "alpha filter mismatch");
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.OTHER, null))
                .equals(Collections.singletonList("future-1")), "OTHER filter dropped an unknown type");
    }

    private static void combinesCategoryAndCaseInsensitiveSearch() {
        List<VersionEntry> catalog = catalog();
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.SNAPSHOT, "24W"))
                .equals(Collections.singletonList("24w33a")), "search should be case-insensitive");
        check(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.RELEASE, "24w").isEmpty(),
                "category and search should combine as AND");
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.ALL, "  B1.7  "))
                .equals(Collections.singletonList("b1.7.3")), "search should trim its query");
        check(ids(VersionCatalogFilter.filter(catalog, null, "future"))
                .equals(Collections.singletonList("future-1")), "null category should behave as ALL");
    }

    private static void searchIncludesTypeAndReleaseTime() {
        List<VersionEntry> catalog = catalog();
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.ALL, "OLD_BETA"))
                .equals(Collections.singletonList("b1.7.3")), "search by raw type failed");
        check(ids(VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.ALL, "2010-09"))
                .equals(Collections.singletonList("a1.2.6")), "search by release date failed");
    }

    private static void filteringDoesNotLoseOrChangeSavedSelection() {
        List<VersionEntry> catalog = catalog();
        String selectedId = "24w33a";
        List<VersionEntry> visible = VersionCatalogFilter.filter(catalog, VersionCatalogFilter.Category.RELEASE, "");
        check(VersionCatalogFilter.findById(visible, selectedId) == null,
                "test precondition: snapshot should be hidden under release filter");
        check("24w33a".equals(selectedId), "filtering must not mutate the independently stored selection");
        check(VersionCatalogFilter.findById(catalog, selectedId) == SNAPSHOT,
                "selection lookup against the full catalog must still find a hidden version");
        check(VersionCatalogFilter.findById(visible, selectedId) == null,
                "selection lookup should not falsely claim hidden version is in visible results");
    }

    private static void handlesEmptyAndMalformedListsAndReturnsImmutableResults() {
        check(VersionCatalogFilter.filter(null, VersionCatalogFilter.Category.ALL, "x").isEmpty(),
                "null catalog should produce an empty result");
        check(VersionCatalogFilter.filter(Collections.<VersionEntry>emptyList(), null, null).isEmpty(),
                "empty catalog should produce an empty result");
        List<VersionEntry> malformed = new ArrayList<VersionEntry>();
        malformed.add(null);
        malformed.add(version("  ", "release", ""));
        malformed.add(FUTURE);
        check(ids(VersionCatalogFilter.filter(malformed, VersionCatalogFilter.Category.ALL, ""))
                .equals(Collections.singletonList("future-1")), "null/blank IDs should not be selectable");
        List<VersionEntry> result = VersionCatalogFilter.filter(catalog(), VersionCatalogFilter.Category.ALL, "");
        try {
            result.add(RELEASE);
            throw new AssertionError("filter output should be immutable");
        } catch (UnsupportedOperationException expected) {
            // Expected.
        }
        check(VersionCatalogFilter.findById(null, "1.21.1") == null, "null catalog lookup should be safe");
        check(VersionCatalogFilter.findById(catalog(), null) == null, "null saved ID lookup should be safe");
    }

    private static VersionEntry version(String id, String type, String releaseTime) {
        return new VersionEntry(id, type, releaseTime);
    }

    private static List<VersionEntry> catalog() {
        return Arrays.asList(RELEASE, SNAPSHOT, BETA, ALPHA, FUTURE);
    }

    private static List<String> ids(List<VersionEntry> entries) {
        List<String> result = new ArrayList<String>();
        for (VersionEntry entry : entries) result.add(entry.id);
        return result;
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
