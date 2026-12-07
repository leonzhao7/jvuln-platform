package com.jvuln.util;

import org.w3c.dom.Element;
import org.w3c.dom.NodeList;
import javax.xml.parsers.DocumentBuilderFactory;
import org.xml.sax.InputSource;
import java.io.StringReader;
import java.net.URI;
import java.util.Arrays;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Canonical source repositories from reference URLs and affected-component Maven SCM metadata. */
public final class SourceRepositoryUrls {
    private static final Set<String> GITHUB_ROUTES = new HashSet<>(Arrays.asList(
            "advisories", "orgs", "users", "topics", "marketplace", "features", "settings", "search",
            "login", "about", "site", "security", "sponsors"));
    private SourceRepositoryUrls() {}

    public static String repository(String value) {
        String text = ValueUtils.text(value).trim().replaceFirst("^scm:git:", "");
        text = text.replaceFirst("^git@(github\\.com|gitee\\.com):", "https://$1/");
        try {
            URI uri = URI.create(text);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.ROOT);
            if (!("github.com".equals(host) || "gitee.com".equals(host))) return "";
            if (uri.getScheme() == null || !uri.getScheme().matches("(?i)https?|git|ssh")) return "";
            String[] parts = ValueUtils.text(uri.getPath()).replaceFirst("^/", "").split("/");
            if (parts.length < 2 || "github.com".equals(host) && GITHUB_ROUTES.contains(parts[0].toLowerCase(Locale.ROOT))) return "";
            String repo = parts[1].replaceFirst("\\.git$", "");
            if (!parts[0].matches("[A-Za-z0-9_.-]+") || !repo.matches("[A-Za-z0-9_.-]+")) return "";
            return "https://" + host + "/" + parts[0] + "/" + repo;
        } catch (IllegalArgumentException error) {
            return "";
        }
    }

    public static String fromPom(String pom) throws Exception {
        DocumentBuilderFactory factory = DocumentBuilderFactory.newInstance();
        factory.setNamespaceAware(true);
        factory.setFeature("http://apache.org/xml/features/disallow-doctype-decl", true);
        factory.setFeature("http://xml.org/sax/features/external-general-entities", false);
        factory.setFeature("http://xml.org/sax/features/external-parameter-entities", false);
        NodeList nodes = factory.newDocumentBuilder().parse(new InputSource(new StringReader(pom)))
                .getElementsByTagNameNS("*", "scm");
        for (int i = 0; i < nodes.getLength(); i++) {
            Element scm = (Element) nodes.item(i);
            for (String field : new String[]{"url", "connection", "developerConnection"}) {
                NodeList values = scm.getElementsByTagNameNS("*", field);
                for (int j = 0; j < values.getLength(); j++) {
                    String repository = repository(values.item(j).getTextContent());
                    if (!repository.isEmpty()) return repository;
                }
            }
        }
        return "";
    }
}
