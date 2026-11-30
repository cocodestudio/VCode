package com.cocode.vcode.ide.data.npm.registry;

import com.cocode.vcode.ide.core.platform.annotations.NonNull;
import com.cocode.vcode.ide.core.platform.annotations.Nullable;
import com.cocode.vcode.ide.core.platform.annotations.VisibleForTesting;

import com.cocode.vcode.ide.data.npm.model.NpmPackageInfo;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;

/**
 * Pure Java HTTP client communicating directly with the npm registry (https://registry.npmjs.org).
 * Uses native {@link HttpURLConnection} and {@link JSONObject} with zero third-party networking overhead.
 */
public final class NpmRegistryClient {

    private static final String REGISTRY_BASE_URL = "https://registry.npmjs.org/";
    private static final String SEARCH_ENDPOINT = "https://registry.npmjs.org/-/v1/search";
    private static final int TIMEOUT_CONNECT_MS = 15000;
    private static final int TIMEOUT_READ_MS = 20000;
    @Nullable
    private static volatile String registryBaseUrlOverride;

    private NpmRegistryClient() {
    }

    @VisibleForTesting
    public static void setRegistryBaseUrlForTest(@Nullable String baseUrl) {
        if (baseUrl == null || baseUrl.trim().isEmpty()) {
            registryBaseUrlOverride = null;
        } else {
            String trimmed = baseUrl.trim();
            registryBaseUrlOverride = trimmed.endsWith("/") ? trimmed : (trimmed + "/");
        }
    }

    @NonNull
    private static String getRegistryBaseUrl() {
        String override = registryBaseUrlOverride;
        return override != null ? override : REGISTRY_BASE_URL;
    }

    /**
     * Searches the npm registry for packages matching the query string.
     *
     * @param query search query
     * @param size  maximum items to return (capped at 50)
     * @return list of matching package info records
     * @throws Exception on network or parsing error
     */
    @NonNull
    public static List<NpmPackageInfo> searchPackages(@NonNull String query, int size) throws Exception {
        int limit = Math.max(1, Math.min(size, 50));
        String encodedQuery = URLEncoder.encode(query.trim(), StandardCharsets.UTF_8.name());
        String urlStr = SEARCH_ENDPOINT + "?text=" + encodedQuery + "&size=" + limit;

        String response = executeHttpGet(urlStr);
        JSONObject root = new JSONObject(response);
        JSONArray objects = root.optJSONArray("objects");

        List<NpmPackageInfo> results = new ArrayList<>();
        if (objects == null) return results;

        for (int i = 0; i < objects.length(); i++) {
            JSONObject item = objects.getJSONObject(i);
            JSONObject pkg = item.optJSONObject("package");
            if (pkg == null) continue;

            String name = pkg.optString("name", "");
            String version = pkg.optString("version", "latest");
            if (name.isEmpty()) continue;

            NpmPackageInfo info = new NpmPackageInfo(name, version);
            info.setDescription(pkg.optString("description", ""));
            info.setLicense(pkg.optString("license", ""));

            JSONObject authorObj = pkg.optJSONObject("author");
            if (authorObj != null && authorObj.has("name")) {
                info.setAuthor(authorObj.optString("name", ""));
            } else {
                JSONObject publisherObj = pkg.optJSONObject("publisher");
                if (publisherObj != null) {
                    info.setAuthor(publisherObj.optString("username", ""));
                }
            }

            results.add(info);
        }

        return results;
    }

    /**
     * Fetches detailed metadata for a specific package from the npm registry.
     * Resolves the latest version and the direct download tarball URL.
     *
     * @param packageName name of the package (e.g. "axios" or "@types/node")
     * @return NpmPackageInfo with resolved version and tarballUrl
     * @throws Exception on network failure or 404
     */
    @NonNull
    public static NpmPackageInfo fetchPackageMetadata(@NonNull String packageName) throws Exception {
        return fetchPackageMetadata(packageName, null);
    }

    /**
     * Fetches package metadata from the npm registry and selects the highest version
     * compatible with {@code versionRange} (supporting {@code ^}, {@code ~}, {@code >=},
     * exact versions, partial versions, compounds, and {@code ||} unions).
     */
    @NonNull
    public static NpmPackageInfo fetchPackageMetadata(@NonNull String packageName,
                                                      @Nullable String versionRange) throws Exception {
        String cleanName = packageName.trim();
        String encodedName;
        if (cleanName.startsWith("@") && cleanName.contains("/")) {
            int slash = cleanName.indexOf('/');
            String scope = cleanName.substring(0, slash);
            String subName = cleanName.substring(slash + 1);
            encodedName = scope + "%2F" + URLEncoder.encode(subName, StandardCharsets.UTF_8.name());
        } else {
            encodedName = URLEncoder.encode(cleanName, StandardCharsets.UTF_8.name());
        }

        String baseUrl = getRegistryBaseUrl();
        String urlStr = baseUrl + encodedName;
        String response;
        try {
            response = executeHttpGet(urlStr, "application/vnd.npm.install-v1+json");
        } catch (NotAcceptableHttpException e) {
            response = executeHttpGet(urlStr, "application/json");
        }
        JSONObject root = new JSONObject(response);
        return resolvePackageMetadata(root, cleanName, versionRange);
    }

    /**
     * Resolves the matching version record and tarball details from an npm registry packument.
     */
    @NonNull
    public static NpmPackageInfo resolvePackageMetadata(@NonNull JSONObject root,
                                                        @NonNull String packageName,
                                                        @Nullable String versionRange) throws Exception {
        String cleanName = packageName.trim();
        String name = root.optString("name", cleanName);
        String description = root.optString("description", "");
        String license = root.optString("license", "");

        String latestVersion = null;
        JSONObject distTags = root.optJSONObject("dist-tags");
        if (distTags != null) {
            String latest = distTags.optString("latest", "");
            if (!latest.isEmpty()) {
                latestVersion = latest;
            }
        }

        JSONObject versions = root.optJSONObject("versions");
        String resolvedVersion = resolveCompatibleVersion(versions, distTags, latestVersion, versionRange, cleanName);

        NpmPackageInfo info = new NpmPackageInfo(name, resolvedVersion);
        info.setDescription(description);
        info.setLicense(license);

        if (versions != null && versions.has(resolvedVersion)) {
            JSONObject verObj = versions.optJSONObject(resolvedVersion);
            if (verObj != null) {
                String verLicense = verObj.optString("license", "");
                if (!verLicense.isEmpty()) {
                    info.setLicense(verLicense);
                }
                JSONObject dist = verObj.optJSONObject("dist");
                if (dist != null) {
                    info.setTarballUrl(dist.optString("tarball", null));
                    info.setUnpackedSize(dist.optLong("unpackedSize", 0));
                    info.setIntegrity(dist.optString("integrity", null));
                }
            }
        }

        // Standard registry tarball URL fallback when dist metadata is omitted
        if (info.getTarballUrl() == null || info.getTarballUrl().isEmpty()) {
            String baseUrl = getRegistryBaseUrl();
            if (cleanName.startsWith("@") && cleanName.contains("/")) {
                String subName = cleanName.substring(cleanName.indexOf('/') + 1);
                info.setTarballUrl(baseUrl + cleanName + "/-/" + subName + "-" + resolvedVersion + ".tgz");
            } else {
                info.setTarballUrl(baseUrl + cleanName + "/-/" + cleanName + "-" + resolvedVersion + ".tgz");
            }
        }

        return info;
    }

    /**
     * Checks whether a concrete semantic version satisfies an npm version range expression
     * ({@code ^}, {@code ~}, {@code >=}, {@code >}, {@code <=}, {@code <}, exact, {@code ||}).
     */
    public static boolean satisfies(@Nullable String version, @Nullable String range) {
        if (version == null || version.trim().isEmpty()) return false;
        SemVer candidate = SemVer.parse(version);
        if (candidate == null) return false;
        return satisfiesInternal(candidate, range, false);
    }

    @NonNull
    private static String resolveCompatibleVersion(@Nullable JSONObject versions,
                                                   @Nullable JSONObject distTags,
                                                   @Nullable String latestVersion,
                                                   @Nullable String versionRange,
                                                   @NonNull String packageName) throws Exception {
        String trimmedRange = versionRange != null ? versionRange.trim() : "";
        boolean wantsLatest = trimmedRange.isEmpty()
                || "latest".equalsIgnoreCase(trimmedRange)
                || "*".equals(trimmedRange)
                || "x".equalsIgnoreCase(trimmedRange);

        if (wantsLatest) {
            if (latestVersion != null && !latestVersion.isEmpty()) {
                return latestVersion;
            }
            if (versions == null || versions.length() == 0) {
                return "latest";
            }
        }

        if (distTags != null && !trimmedRange.isEmpty() && distTags.has(trimmedRange)) {
            String tagged = distTags.optString(trimmedRange, "");
            if (!tagged.isEmpty()) {
                return tagged;
            }
        }

        if (versions == null || versions.length() == 0) {
            if (wantsLatest || latestVersion != null) {
                return latestVersion != null ? latestVersion : "latest";
            }
            // No versions map in response: strip simple comparator prefix for fallback tarball URL
            String stripped = trimmedRange.replaceAll("^[~^>=<\\s]+", "");
            return stripped.isEmpty() ? "latest" : stripped;
        }

        // Exact key fast-path (covers exact strings and non-standard exact tags)
        if (!trimmedRange.isEmpty() && versions.has(trimmedRange)) {
            return trimmedRange;
        }

        String bestStableKey = null;
        SemVer bestStableVer = null;
        String bestAnyKey = null;
        SemVer bestAnyVer = null;

        Iterator<String> keys = versions.keys();
        while (keys.hasNext()) {
            String key = keys.next();
            SemVer parsed = SemVer.parse(key);
            if (parsed == null) continue;

            if (wantsLatest) {
                if (!parsed.isPrerelease() && (bestStableVer == null || parsed.compareTo(bestStableVer) > 0)) {
                    bestStableVer = parsed;
                    bestStableKey = key;
                }
                if (bestAnyVer == null || parsed.compareTo(bestAnyVer) > 0) {
                    bestAnyVer = parsed;
                    bestAnyKey = key;
                }
                continue;
            }

            if (satisfiesInternal(parsed, trimmedRange, false)) {
                if (bestStableVer == null || parsed.compareTo(bestStableVer) > 0) {
                    bestStableVer = parsed;
                    bestStableKey = key;
                }
            }
            if (satisfiesInternal(parsed, trimmedRange, true)) {
                if (bestAnyVer == null || parsed.compareTo(bestAnyVer) > 0) {
                    bestAnyVer = parsed;
                    bestAnyKey = key;
                }
            }
        }

        if (bestStableKey != null) {
            return bestStableKey;
        }
        if (bestAnyKey != null) {
            return bestAnyKey;
        }
        if (wantsLatest && latestVersion != null) {
            return latestVersion;
        }
        throw new Exception("No version matching '" + trimmedRange + "' found for " + packageName);
    }

    private static boolean satisfiesInternal(@NonNull SemVer candidate,
                                             @Nullable String rawRange,
                                             boolean allowPrerelease) {
        if (rawRange == null) return !candidate.isPrerelease() || allowPrerelease;
        String range = rawRange.trim();
        if (range.isEmpty() || "*".equals(range) || "latest".equalsIgnoreCase(range) || "x".equalsIgnoreCase(range)) {
            return !candidate.isPrerelease() || allowPrerelease;
        }

        String[] orBranches = range.split("\\|\\|");
        for (String branch : orBranches) {
            if (satisfiesComparatorSet(candidate, branch.trim(), allowPrerelease)) {
                return true;
            }
        }
        return false;
    }

    private static boolean satisfiesComparatorSet(@NonNull SemVer candidate,
                                                  @NonNull String comparatorSet,
                                                  boolean allowPrerelease) {
        if (comparatorSet.isEmpty() || "*".equals(comparatorSet) || "x".equalsIgnoreCase(comparatorSet)) {
            return !candidate.isPrerelease() || allowPrerelease;
        }

        // Normalize space around comparator operators (`>= 1.2.3` -> `>=1.2.3`) and hyphen ranges
        int hyphenIdx = comparatorSet.indexOf(" - ");
        if (hyphenIdx > 0) {
            String left = comparatorSet.substring(0, hyphenIdx).trim();
            String right = comparatorSet.substring(hyphenIdx + 3).trim();
            return satisfiesSingleComparator(candidate, ">=" + left, allowPrerelease)
                    && satisfiesSingleComparator(candidate, "<=" + right, allowPrerelease);
        }

        String collapsed = comparatorSet.trim().replaceAll("(>=|<=|>|<|=|\\^|~)\\s+", "$1");
        String[] tokens = collapsed.split("\\s+");

        boolean explicitlyAllowsPrerelease = allowPrerelease;
        for (String token : tokens) {
            if (token.isEmpty()) continue;
            if (hasMatchingPrereleaseTuple(candidate, token)) {
                explicitlyAllowsPrerelease = true;
            }
            if (!satisfiesSingleComparator(candidate, token, explicitlyAllowsPrerelease)) {
                return false;
            }
        }
        return true;
    }

    private static boolean hasMatchingPrereleaseTuple(@NonNull SemVer candidate, @NonNull String token) {
        String stripped = token.replaceAll("^[~^>=<v]+", "");
        SemVer target = SemVer.parsePartial(stripped, true);
        return target != null
                && target.isPrerelease()
                && candidate.isPrerelease()
                && candidate.major == target.major
                && candidate.minor == target.minor
                && candidate.patch == target.patch;
    }

    private static boolean satisfiesSingleComparator(@NonNull SemVer candidate,
                                                     @NonNull String token,
                                                     boolean allowPrerelease) {
        String t = token.trim();
        if (t.isEmpty() || "*".equals(t) || "x".equalsIgnoreCase(t)) {
            return !candidate.isPrerelease() || allowPrerelease;
        }

        if (candidate.isPrerelease() && !allowPrerelease) {
            return false;
        }

        String op;
        String verStr;
        if (t.startsWith(">=") || t.startsWith("<=")) {
            op = t.substring(0, 2);
            verStr = t.substring(2).trim();
        } else if (t.startsWith(">") || t.startsWith("<") || t.startsWith("=") || t.startsWith("^") || t.startsWith("~")) {
            op = t.substring(0, 1);
            verStr = t.substring(1).trim();
        } else {
            op = "";
            verStr = t;
        }

        ParsedSpec spec = ParsedSpec.parse(verStr);
        if (spec == null) {
            return false;
        }

        if ("*".equals(spec.rawMajor) || "x".equalsIgnoreCase(spec.rawMajor)) {
            return true;
        }

        if ("^".equals(op)) {
            SemVer lower = new SemVer(spec.major, spec.hasMinor ? spec.minor : 0, spec.hasPatch ? spec.patch : 0, spec.prerelease);
            if (candidate.compareTo(lower) < 0) return false;
            SemVer upper;
            if (!spec.hasMinor) {
                upper = new SemVer(spec.major + 1, 0, 0, null);
            } else if (spec.major > 0) {
                upper = new SemVer(spec.major + 1, 0, 0, null);
            } else if (!spec.hasPatch || spec.minor > 0) {
                upper = new SemVer(0, spec.minor + 1, 0, null);
            } else {
                upper = new SemVer(0, 0, spec.patch + 1, null);
            }
            return compareCoreWithPrereleaseGuard(candidate, upper) < 0;
        }

        if ("~".equals(op)) {
            SemVer lower = new SemVer(spec.major, spec.hasMinor ? spec.minor : 0, spec.hasPatch ? spec.patch : 0, spec.prerelease);
            if (candidate.compareTo(lower) < 0) return false;
            SemVer upper = !spec.hasMinor
                    ? new SemVer(spec.major + 1, 0, 0, null)
                    : new SemVer(spec.major, spec.minor + 1, 0, null);
            return compareCoreWithPrereleaseGuard(candidate, upper) < 0;
        }

        if (">=".equals(op)) {
            SemVer bound = new SemVer(spec.major, spec.hasMinor ? spec.minor : 0, spec.hasPatch ? spec.patch : 0, spec.prerelease);
            return candidate.compareTo(bound) >= 0;
        }

        if (">".equals(op)) {
            if (!spec.hasMinor) {
                return candidate.compareTo(new SemVer(spec.major + 1, 0, 0, null)) >= 0;
            }
            if (!spec.hasPatch) {
                return candidate.compareTo(new SemVer(spec.major, spec.minor + 1, 0, null)) >= 0;
            }
            SemVer bound = new SemVer(spec.major, spec.minor, spec.patch, spec.prerelease);
            return candidate.compareTo(bound) > 0;
        }

        if ("<=".equals(op)) {
            if (!spec.hasMinor) {
                return compareCoreWithPrereleaseGuard(candidate, new SemVer(spec.major + 1, 0, 0, null)) < 0;
            }
            if (!spec.hasPatch) {
                return compareCoreWithPrereleaseGuard(candidate, new SemVer(spec.major, spec.minor + 1, 0, null)) < 0;
            }
            SemVer bound = new SemVer(spec.major, spec.minor, spec.patch, spec.prerelease);
            return candidate.compareTo(bound) <= 0;
        }

        if ("<".equals(op)) {
            SemVer bound = new SemVer(spec.major, spec.hasMinor ? spec.minor : 0, spec.hasPatch ? spec.patch : 0, spec.prerelease);
            return compareCoreWithPrereleaseGuard(candidate, bound) < 0;
        }

        // Exact version or partial/wildcard range (e.g. "1.2", "1.2.x", "1.2.3", "=1.2.3")
        if (!spec.hasMinor) {
            return candidate.major == spec.major;
        }
        if (!spec.hasPatch) {
            return candidate.major == spec.major && candidate.minor == spec.minor;
        }
        SemVer exact = new SemVer(spec.major, spec.minor, spec.patch, spec.prerelease);
        return candidate.compareTo(exact) == 0;
    }

    /**
     * Prevents a pre-release on the exclusive upper boundary (e.g. {@code 2.0.0-alpha.1}
     * against upper bound {@code <2.0.0}) from slipping inside {@code ^1.0.0}.
     */
    private static int compareCoreWithPrereleaseGuard(@NonNull SemVer candidate, @NonNull SemVer upper) {
        if (candidate.isPrerelease() && upper.prerelease == null
                && candidate.major == upper.major
                && candidate.minor == upper.minor
                && candidate.patch == upper.patch) {
            return 0;
        }
        return candidate.compareTo(upper);
    }

    private static final class ParsedSpec {
        final String rawMajor;
        final int major;
        final boolean hasMinor;
        final int minor;
        final boolean hasPatch;
        final int patch;
        @Nullable
        final String prerelease;

        ParsedSpec(String rawMajor, int major, boolean hasMinor, int minor, boolean hasPatch, int patch, @Nullable String prerelease) {
            this.rawMajor = rawMajor;
            this.major = major;
            this.hasMinor = hasMinor;
            this.minor = minor;
            this.hasPatch = hasPatch;
            this.patch = patch;
            this.prerelease = prerelease;
        }

        @Nullable
        static ParsedSpec parse(@Nullable String raw) {
            if (raw == null) return null;
            String s = raw.trim();
            if (s.startsWith("v") || s.startsWith("V")) {
                s = s.substring(1);
            }
            int plus = s.indexOf('+');
            if (plus >= 0) {
                s = s.substring(0, plus);
            }
            String prerelease = null;
            int dash = s.indexOf('-');
            if (dash >= 0) {
                prerelease = s.substring(dash + 1);
                s = s.substring(0, dash);
            }
            String[] parts = s.split("\\.");
            if (parts.length == 0 || parts[0].isEmpty()) return null;
            String rawMaj = parts[0].trim();
            if ("*".equals(rawMaj) || "x".equalsIgnoreCase(rawMaj)) {
                return new ParsedSpec("*", 0, false, 0, false, 0, null);
            }
            int maj;
            try {
                maj = Integer.parseInt(rawMaj);
            } catch (NumberFormatException e) {
                return null;
            }
            boolean hasMin = false;
            int min = 0;
            if (parts.length >= 2) {
                String p1 = parts[1].trim();
                if (!"*".equals(p1) && !"x".equalsIgnoreCase(p1)) {
                    try {
                        min = Integer.parseInt(p1);
                        hasMin = true;
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
            }
            boolean hasPat = false;
            int pat = 0;
            if (parts.length >= 3) {
                String p2 = parts[2].trim();
                if (!"*".equals(p2) && !"x".equalsIgnoreCase(p2)) {
                    try {
                        pat = Integer.parseInt(p2);
                        hasPat = true;
                    } catch (NumberFormatException e) {
                        return null;
                    }
                }
            }
            return new ParsedSpec(rawMaj, maj, hasMin, min, hasPat, pat, prerelease);
        }
    }

    private static final class SemVer implements Comparable<SemVer> {
        final int major;
        final int minor;
        final int patch;
        @Nullable
        final String prerelease;

        SemVer(int major, int minor, int patch, @Nullable String prerelease) {
            this.major = major;
            this.minor = minor;
            this.patch = patch;
            this.prerelease = (prerelease != null && !prerelease.isEmpty()) ? prerelease : null;
        }

        boolean isPrerelease() {
            return prerelease != null;
        }

        @Nullable
        static SemVer parse(@Nullable String raw) {
            return parsePartial(raw, false);
        }

        @Nullable
        static SemVer parsePartial(@Nullable String raw, boolean allowMissingParts) {
            ParsedSpec spec = ParsedSpec.parse(raw);
            if (spec == null || "*".equals(spec.rawMajor)) return null;
            if (!allowMissingParts && (!spec.hasMinor || !spec.hasPatch)) {
                return null;
            }
            return new SemVer(spec.major, spec.hasMinor ? spec.minor : 0, spec.hasPatch ? spec.patch : 0, spec.prerelease);
        }

        @Override
        public int compareTo(@NonNull SemVer other) {
            if (this.major != other.major) return Integer.compare(this.major, other.major);
            if (this.minor != other.minor) return Integer.compare(this.minor, other.minor);
            if (this.patch != other.patch) return Integer.compare(this.patch, other.patch);

            if (this.prerelease == null && other.prerelease == null) return 0;
            if (this.prerelease == null) return 1;
            if (other.prerelease == null) return -1;

            String[] a = this.prerelease.split("\\.");
            String[] b = other.prerelease.split("\\.");
            int max = Math.max(a.length, b.length);
            for (int i = 0; i < max; i++) {
                if (i >= a.length) return -1;
                if (i >= b.length) return 1;
                int cmp = comparePrereleaseId(a[i], b[i]);
                if (cmp != 0) return cmp;
            }
            return 0;
        }

        private static int comparePrereleaseId(@NonNull String a, @NonNull String b) {
            boolean aNum = isNumeric(a);
            boolean bNum = isNumeric(b);
            if (aNum && bNum) {
                return Long.compare(Long.parseLong(a), Long.parseLong(b));
            }
            if (aNum) return -1;
            if (bNum) return 1;
            return a.toLowerCase(Locale.ROOT).compareTo(b.toLowerCase(Locale.ROOT));
        }

        private static boolean isNumeric(@NonNull String s) {
            if (s.isEmpty()) return false;
            for (int i = 0; i < s.length(); i++) {
                if (!Character.isDigit(s.charAt(i))) return false;
            }
            return true;
        }
    }

    private static String executeHttpGet(String urlString) throws Exception {
        return executeHttpGet(urlString, "application/json");
    }

    private static String executeHttpGet(String urlString, String acceptHeader) throws Exception {
        URL url = new URL(urlString);
        HttpURLConnection conn = (HttpURLConnection) url.openConnection();
        conn.setRequestMethod("GET");
        conn.setConnectTimeout(TIMEOUT_CONNECT_MS);
        conn.setReadTimeout(TIMEOUT_READ_MS);
        conn.setInstanceFollowRedirects(true);
        conn.setRequestProperty("User-Agent", "VCode-IDE-Mobile/1.0");
        conn.setRequestProperty("Accept", acceptHeader);

        int code = conn.getResponseCode();
        if (code == HttpURLConnection.HTTP_NOT_ACCEPTABLE) {
            conn.disconnect();
            throw new NotAcceptableHttpException(code);
        }
        if (code != HttpURLConnection.HTTP_OK) {
            conn.disconnect();
            throw new Exception("npm registry HTTP error: " + code);
        }

        StringBuilder sb = new StringBuilder();
        try (InputStream in = conn.getInputStream();
             BufferedReader reader = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))) {
            char[] buffer = new char[4096];
            int read;
            while ((read = reader.read(buffer)) != -1) {
                sb.append(buffer, 0, read);
            }
        } finally {
            conn.disconnect();
        }
        return sb.toString();
    }

    private static final class NotAcceptableHttpException extends Exception {
        NotAcceptableHttpException(int code) {
            super("HTTP " + code + " Not Acceptable");
        }
    }
}
