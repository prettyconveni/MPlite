package io.github.abdurazaaqmohammed.feature.files.network;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.Locale;

import okhttp3.HttpUrl;

/**
 * RFC 7616 Digest authentication: MD5, SHA-256 and their -sess variants, with
 * or without qop=auth. Many NAS boxes and Apache/Nginx WebDAV deployments only
 * offer Digest, where a plain Basic header always comes back as HTTP 401.
 */
final class DigestAuth {
    private final String username;
    private final String realm;
    private final String nonce;
    private final String opaque;
    private final String algorithm;
    private final String qop;
    private final byte[] ha1;
    private final int declared;
    private int counter;

    private DigestAuth(String username, String password, Params params) {
        this.username = username;
        realm = params.value("realm", "");
        nonce = params.value("nonce", "");
        opaque = params.value("opaque", "");
        String declaredAlgorithm = params.value("algorithm", "MD5").toUpperCase(Locale.ROOT);
        boolean session = declaredAlgorithm.endsWith("-SESS");
        algorithm = session ? declaredAlgorithm.substring(0, declaredAlgorithm.length() - 5) : declaredAlgorithm;
        if (!algorithm.equals("MD5") && !algorithm.equals("SHA-256"))
            throw new IllegalArgumentException("Unsupported Digest algorithm");
        String offered = params.value("qop", "");
        qop = offered.isEmpty() ? "" : pickQop(offered);
        this.declared = session ? 1 : 0;
        ha1 = digest(algorithm, username + ":" + realm + ":" + password);
        if (nonce.isEmpty()) throw new IllegalArgumentException("Digest nonce missing");
    }

    /** Returns a usable challenge for this user, or null when the header offers no Digest. */
    static DigestAuth parse(String headers, String username, String password) {
        if (headers == null || headers.isEmpty() || username == null || username.isEmpty()) return null;
        int start = indexOfScheme(headers, "digest");
        if (start < 0) return null;
        Params params = Params.parse(headers.substring(start + "digest".length()));
        if (params == null) return null;
        try {
            return new DigestAuth(username, password == null ? "" : password, params);
        } catch (IllegalArgumentException | IllegalStateException invalid) {
            return null;
        }
    }

    /** A digest header for one request: nonce counts must be unique per nonce. */
    synchronized String authorization(String method, HttpUrl url) {
        String cnonce = Long.toHexString(System.nanoTime());
        String uri = url.encodedPath() + (url.encodedQuery() == null ? "" : "?" + url.encodedQuery());
        String nc = String.format(Locale.ROOT, "%08x", ++counter);
        byte[] a1 = ha1;
        if (declared == 1) a1 = digest(algorithm, hex(ha1) + ":" + nonce + ":" + cnonce);
        String ha2 = hex(digest(algorithm, method + ":" + uri));
        String response = qop.isEmpty()
                ? hex(digest(algorithm, hex(a1) + ":" + nonce + ":" + ha2))
                : hex(digest(algorithm, hex(a1) + ":" + nonce + ":" + nc + ":" + cnonce + ":"
                + qop + ":" + ha2));
        String header = "Digest username=\"" + quote(username) + "\", realm=\"" + quote(realm)
                + "\", nonce=\"" + quote(nonce) + "\", uri=\"" + quote(uri)
                + "\", response=\"" + response + "\"";
        if (!qop.isEmpty())
            header += ", qop=" + qop + ", nc=" + nc + ", cnonce=\"" + quote(cnonce) + "\"";
        // MD5 is the default algorithm; only name one when the server did.
        if (!"MD5".equals(algorithm) || declared == 1)
            header += ", algorithm=" + algorithm + (declared == 1 ? "-sess" : "");
        if (!opaque.isEmpty()) header += ", opaque=\"" + quote(opaque) + "\"";
        return header;
    }

    private static String pickQop(String offered) {
        for (String token : offered.split(",")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (trimmed.equals("auth")) return "auth";
        }
        return "";
    }

    private static int indexOfScheme(String headers, String scheme) {
        String lower = headers.toLowerCase(Locale.ROOT);
        int from = 0;
        while (true) {
            int at = lower.indexOf(scheme, from);
            if (at < 0) return -1;
            boolean boundary = at == 0 || lower.charAt(at - 1) == ',' || lower.charAt(at - 1) == ' '
                    || lower.charAt(at - 1) == '\n';
            int after = at + scheme.length();
            boolean spaced = after < lower.length() && (lower.charAt(after) == ' ' || lower.charAt(after) == '\t');
            if (boundary && spaced) return at;
            from = at + scheme.length();
        }
    }

    private static String quote(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }

    private static String hex(byte[] bytes) {
        StringBuilder out = new StringBuilder(bytes.length * 2);
        for (byte b : bytes) out.append(Integer.toHexString((b & 0xff) | 0x100), 1, 3);
        return out.toString();
    }

    private static byte[] digest(String algorithm, String input) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256".equals(algorithm) ? "SHA-256" : "MD5");
            return md.digest(input.getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    /** Minimal comma-aware parser for the challenge parameter list. */
    private static final class Params {
        private final String source;
        private final int[] position = {0};

        private Params(String source) { this.source = source; }

        static Params parse(String source) {
            return source == null ? null : new Params(source);
        }

        String value(String key, String fallback) {
            String found = scan(key);
            return found == null ? fallback : found;
        }

        private String scan(String key) {
            position[0] = 0;
            while (position[0] < source.length()) {
                skipSeparators();
                int nameStart = position[0];
                while (position[0] < source.length() && !isBreak(source.charAt(position[0])))
                    position[0]++;
                String name = source.substring(nameStart, position[0]).trim();
                if (position[0] < source.length() && source.charAt(position[0]) == '=') {
                    position[0]++;
                    String value = readValue();
                    if (name.equalsIgnoreCase(key)) return value;
                }
            }
            return null;
        }

        private void skipSeparators() {
            while (position[0] < source.length()) {
                char c = source.charAt(position[0]);
                if (c == ',' || c == ' ' || c == '\t' || c == '\n' || c == '\r') position[0]++;
                else break;
            }
        }

        private static boolean isBreak(char c) {
            return c == ',' || c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '=';
        }

        private String readValue() {
            skipWhitespace();
            if (position[0] >= source.length()) return "";
            StringBuilder out = new StringBuilder();
            if (source.charAt(position[0]) == '"') {
                position[0]++;
                while (position[0] < source.length()) {
                    char c = source.charAt(position[0]++);
                    if (c == '\\' && position[0] < source.length()) {
                        out.append(source.charAt(position[0]++));
                    } else if (c == '"') {
                        return out.toString();
                    } else out.append(c);
                }
                return out.toString();
            }
            while (position[0] < source.length() && source.charAt(position[0]) != ',')
                out.append(source.charAt(position[0]++));
            return out.toString().trim();
        }

        private void skipWhitespace() {
            while (position[0] < source.length()
                    && (source.charAt(position[0]) == ' ' || source.charAt(position[0]) == '\t')) position[0]++;
        }
    }
}
