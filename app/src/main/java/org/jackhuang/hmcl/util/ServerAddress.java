package org.jackhuang.hmcl.util;

/**
 * FusionGL 替身：HMCL 的服务器地址解析。
 *
 * 上游 DefaultLauncher 用它把 "host:port" 拆成 --server / --port。
 * 这里只实现 DefaultLauncher 用到的最小集合。
 */
public final class ServerAddress {

    private final String host;
    private final int port;

    private ServerAddress(String host, int port) {
        this.host = host;
        this.port = port;
    }

    public static ServerAddress parse(String address) {
        if (address == null) {
            throw new IllegalArgumentException("null address");
        }
        String s = address.trim();
        if (s.isEmpty()) {
            throw new IllegalArgumentException("empty address");
        }
        // 去掉可能的协议前缀
        int scheme = s.indexOf("://");
        if (scheme >= 0) {
            s = s.substring(scheme + 3);
        }
        int slash = s.indexOf('/');
        if (slash >= 0) {
            s = s.substring(0, slash);
        }
        String host = s;
        int port = -1;
        // IPv6 形如 [::1]:25565
        if (s.startsWith("[")) {
            int end = s.indexOf(']');
            if (end < 0) {
                throw new IllegalArgumentException("invalid IPv6 address: " + address);
            }
            host = s.substring(1, end);
            if (end + 1 < s.length() && s.charAt(end + 1) == ':') {
                port = Integer.parseInt(s.substring(end + 2));
            }
        } else {
            int colon = s.lastIndexOf(':');
            if (colon >= 0) {
                host = s.substring(0, colon);
                try {
                    port = Integer.parseInt(s.substring(colon + 1));
                } catch (NumberFormatException e) {
                    throw new IllegalArgumentException("invalid port in " + address, e);
                }
            }
        }
        if (host.isEmpty()) {
            throw new IllegalArgumentException("empty host in " + address);
        }
        return new ServerAddress(host, port);
    }

    public String getHost() {
        return host;
    }

    public int getPort() {
        return port;
    }

    @Override
    public String toString() {
        return port < 0 ? host : host + ":" + port;
    }
}
