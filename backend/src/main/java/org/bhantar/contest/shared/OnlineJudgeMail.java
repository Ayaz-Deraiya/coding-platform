package org.bhantar.contest.shared;

import jakarta.mail.internet.InternetAddress;
import java.io.UnsupportedEncodingException;
import java.net.URI;
import java.nio.charset.StandardCharsets;

public final class OnlineJudgeMail {
    private OnlineJudgeMail() {}

    public static String sender(String configuredAddress) {
        if (configuredAddress.isBlank()) return configuredAddress;
        try {
            InternetAddress address = new InternetAddress(configuredAddress, true);
            address.setPersonal("Online Judge", StandardCharsets.UTF_8.name());
            return address.toString();
        } catch (jakarta.mail.internet.AddressException | UnsupportedEncodingException ex) {
            throw new IllegalArgumentException("Invalid Online Judge sender address", ex);
        }
    }

    public static String invitationBaseUrl(String configuredUrl, String fallbackOrigin, boolean senderConfigured) {
        String baseUrl = configuredUrl == null ? "" : configuredUrl.trim();
        if (baseUrl.isBlank()) {
            if (!senderConfigured || !isAllowedPublicUrl(fallbackOrigin)) return "";
            baseUrl = fallbackOrigin.trim();
        }
        if (!isAllowedPublicUrl(baseUrl)) {
            throw new IllegalArgumentException(
                "Invitation links must use HTTPS, except for localhost development");
        }
        return baseUrl.replaceAll("/+$", "");
    }

    private static boolean isAllowedPublicUrl(String value) {
        if (value == null || value.isBlank()) return false;
        try {
            URI uri = URI.create(value);
            String scheme = uri.getScheme();
            String host = uri.getHost();
            boolean https = "https".equalsIgnoreCase(scheme);
            boolean localHttp = "http".equalsIgnoreCase(scheme)
                && ("localhost".equalsIgnoreCase(host) || "127.0.0.1".equals(host));
            return (https || localHttp) && uri.getUserInfo() == null && host != null
                && uri.getQuery() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException error) {
            return false;
        }
    }
}
