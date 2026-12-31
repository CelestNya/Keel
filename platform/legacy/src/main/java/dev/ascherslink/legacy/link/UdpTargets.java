package dev.ascherslink.legacy.link;

/** Parser and normalizer for optional per-server UDP acceleration endpoints. Pure Java (unit-testable). */
public final class UdpTargets {
    public static final class Parsed {
        public final String host;
        public final int port;
        public final String raw;

        Parsed(String host, int port, String raw) {
            this.host = host;
            this.port = port;
            this.raw = raw;
        }

        @Override public String toString() { return format(host, port); }
    }

    private UdpTargets() {}

    /** Returns null for blank input. Throws IllegalArgumentException for malformed non-blank input. */
    public static Parsed parse(String text, String mainHost, int mainPort) {
        if (text == null) return null;
        String s = text.trim();
        if (s.isEmpty()) return null;
        if (s.length() > 255) throw new IllegalArgumentException("UDP 地址过长");

        String host;
        int port = mainPort;
        if (s.charAt(0) == '[') {
            int close = s.indexOf(']');
            if (close < 0) throw new IllegalArgumentException("IPv6 地址缺少 ]");
            host = s.substring(1, close);
            String rest = s.substring(close + 1).trim();
            if (!rest.isEmpty()) {
                if (!rest.startsWith(":")) throw new IllegalArgumentException("IPv6 地址格式错误");
                port = parsePort(rest.substring(1));
            }
        } else {
            int firstColon = s.indexOf(':');
            int lastColon = s.lastIndexOf(':');
            if (firstColon >= 0 && firstColon != lastColon) {
                // Bare IPv6 literal without brackets: treat whole as host with mainPort.
                host = s;
            } else if (firstColon >= 0) {
                host = s.substring(0, firstColon).trim();
                String portPart = s.substring(firstColon + 1).trim();
                port = portPart.isEmpty() ? mainPort : parsePort(portPart);
            } else {
                host = s;
            }
        }
        if (host.isEmpty() || host.length() > 190) throw new IllegalArgumentException("UDP 主机不能为空");
        if (port < 1 || port > 65535) throw new IllegalArgumentException("UDP 端口范围 1-65535");
        return new Parsed(host, port, s);
    }

    private static int parsePort(String part) {
        try {
            int p = Integer.parseInt(part.trim());
            if (p < 1 || p > 65535) throw new IllegalArgumentException("UDP 端口范围 1-65535");
            return p;
        } catch (NumberFormatException e) {
            throw new IllegalArgumentException("UDP 端口不是数字");
        }
    }

    public static String format(String host, int port) {
        if (host.indexOf(':') >= 0 && !host.startsWith("[")) return "[" + host + "]:" + port;
        return host + ":" + port;
    }

    /** Extracts (host, port) from a ServerData address like example.com:25565 or [::1]:25565. */
    public static String[] splitMain(String mainAddress) {
        String s = mainAddress == null ? "" : mainAddress.trim();
        if (s.startsWith("[")) {
            int c = s.indexOf(']');
            if (c > 0) {
                String host = s.substring(1, c);
                String rest = s.substring(c + 1);
                int port = rest.startsWith(":") ? safePort(rest.substring(1), 25565) : 25565;
                return new String[]{host, Integer.toString(port)};
            }
        }
        int colon = s.lastIndexOf(':');
        if (colon > 0 && s.indexOf(':') == colon) {
            return new String[]{s.substring(0, colon), Integer.toString(safePort(s.substring(colon + 1), 25565))};
        }
        return new String[]{s, "25565"};
    }

    private static int safePort(String s, int fallback) {
        try {
            int p = Integer.parseInt(s.trim());
            return p >= 1 && p <= 65535 ? p : fallback;
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    public static String mainKey(String host, int port) {
        return host.toLowerCase(java.util.Locale.ROOT) + ":" + port;
    }
}
