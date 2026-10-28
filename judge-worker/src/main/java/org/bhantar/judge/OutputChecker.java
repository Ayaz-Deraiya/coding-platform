package org.bhantar.judge;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;

public final class OutputChecker {
    private OutputChecker() {}
    public static boolean exact(byte[] expected, byte[] actual) {
        return normalize(expected).equals(normalize(actual));
    }
    public static boolean tokens(byte[] expected, byte[] actual) {
        return tokenize(expected).equals(tokenize(actual));
    }
    private static java.util.List<String> tokenize(byte[] data) {
        String value = new String(data, StandardCharsets.UTF_8).trim();
        return value.isEmpty() ? java.util.List.of() : Arrays.asList(value.split("\\s+"));
    }
    private static String normalize(byte[] data) {
        return new String(data, StandardCharsets.UTF_8).replace("\r\n", "\n").replace('\r', '\n').stripTrailing();
    }
}
