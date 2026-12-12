package uk.appsthatmatter.koonj.server.connectorruntime;

/**
 * Orders connector versions by semantic-versioning precedence: {@code 1.10.0} after {@code 1.9.3}, a release after
 * its pre-releases, {@code rc.10} after {@code rc.9}, and build metadata ({@code +build.5}) ignored.
 */
final class ConnectorVersions {
    private ConnectorVersions() {}

    static int compare(String left, String right) {
        String[] a = withoutBuild(left).split("-", 2);
        String[] b = withoutBuild(right).split("-", 2);
        int compared = identifiers(a[0].split("\\."), b[0].split("\\."), true);
        if (compared != 0) return compared;
        // A release sorts after its pre-releases.
        if (a.length != b.length) return a.length == 1 ? 1 : -1;
        return a.length == 1 ? 0 : identifiers(a[1].split("\\."), b[1].split("\\."), false);
    }

    private static String withoutBuild(String version) {
        int plus = version.indexOf('+');
        return plus < 0 ? version : version.substring(0, plus);
    }

    /** Compares dot-separated identifiers: numbers numerically and before text, text in ASCII order. */
    private static int identifiers(String[] x, String[] y, boolean padWithZero) {
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            if (i >= x.length || i >= y.length) {
                if (!padWithZero) return i >= x.length ? -1 : 1;
                String present = i >= x.length ? y[i] : x[i];
                if (numeric(present) && Long.parseLong(present) == 0) continue;
                return i >= x.length ? -1 : 1;
            }
            boolean xn = numeric(x[i]);
            boolean yn = numeric(y[i]);
            int compared = xn && yn ? Long.compare(Long.parseLong(x[i]), Long.parseLong(y[i]))
                    : xn ? -1 : yn ? 1 : x[i].compareTo(y[i]);
            if (compared != 0) return compared;
        }
        return 0;
    }

    private static boolean numeric(String identifier) {
        return !identifier.isEmpty() && identifier.length() <= 18 && identifier.chars().allMatch(Character::isDigit);
    }
}
