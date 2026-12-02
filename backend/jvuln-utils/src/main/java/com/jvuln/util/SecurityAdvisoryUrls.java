package com.jvuln.util;

import java.net.URI;
import java.util.Locale;
import java.util.regex.Pattern;

/** Recognizes URLs on established advisory sites without assuming that an entire domain is advisory content. */
public final class SecurityAdvisoryUrls {

    private static final Pattern GITHUB_ADVISORIES = Pattern.compile(
            "^/(?:advisories|[^/]+/[^/]+/security/advisories)(?:/|$)");
    private static final Pattern TOMCAT_SECURITY = Pattern.compile("/security-[0-9]+\\.html/?");

    private SecurityAdvisoryUrls() {
    }

    public static boolean isKnownAdvisory(String value) {
        try {
            return isKnownAdvisory(URI.create(ValueUtils.text(value).trim()));
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    public static boolean isKnownAdvisory(URI uri) {
        if (uri.getHost() == null || uri.getPath() == null
                || !("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
            return false;
        }
        String path = uri.getPath().toLowerCase(Locale.ROOT);
        switch (uri.getHost().toLowerCase(Locale.ROOT)) {
            case "github.com":
                return GITHUB_ADVISORIES.matcher(path).find();
            case "nvd.nist.gov":
                return path.startsWith("/vuln/detail/");
            case "osv.dev":
                return path.startsWith("/vulnerability/");
            case "cve.org":
            case "www.cve.org":
                return "/cverecord".equals(path) || "/cverecord/".equals(path);
            case "cve.mitre.org":
                return "/cgi-bin/cvename.cgi".equals(path);
            case "tomcat.apache.org":
                return TOMCAT_SECURITY.matcher(path).matches();
            default:
                return false;
        }
    }
}
