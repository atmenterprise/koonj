package uk.appsthatmatter.koonj.server.entity;

import jakarta.persistence.AttributeConverter;
import uk.appsthatmatter.koonj.server.connector.StoragePaths;

/** How files are packed into one before they are archived. The packed file is stored beside the originals' path. */
public enum Compression {
    ZIP(".zip"), TAR_GZ(".tar.gz");

    private final String extension;

    Compression(String extension) { this.extension = extension; }

    /** The path of the packed file for a file or folder: {@code docs/2019/} becomes {@code docs/2019.zip}. */
    public String bundlePath(String path) { return StoragePaths.trimTrailingSlashes(path) + extension; }

    /** The file or folder that {@link #bundlePath} was made from, without a trailing slash. */
    public String originalPath(String bundlePath) {
        if (!bundlePath.endsWith(extension) || bundlePath.length() == extension.length()) {
            throw new IllegalArgumentException("Expected a " + extension + " path");
        }
        return bundlePath.substring(0, bundlePath.length() - extension.length());
    }

    /** The format a path's extension suggests, or {@code null}. */
    public static Compression ofPath(String path) {
        for (Compression format : values()) {
            if (path.endsWith(format.extension) && path.length() > format.extension.length()) return format;
        }
        return null;
    }

    /** Stores the name in a plain column. An enum column gets a check constraint, which Hibernate never widens for new formats. */
    public static class Name implements AttributeConverter<Compression, String> {
        @Override public String convertToDatabaseColumn(Compression format) { return format == null ? null : format.name(); }
        @Override public Compression convertToEntityAttribute(String name) { return name == null ? null : valueOf(name); }
    }
}
