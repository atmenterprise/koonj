package uk.appsthatmatter.koonj.server.entity;

import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/** A broad file type derived from the extension. The console's file icons in {@code catalogView.ts} use the same groups. */
public enum FileCategory {
    VIDEO("mov", "mp4", "m4v", "mkv", "avi", "mxf", "webm", "r3d", "braw", "prores", "wmv", "mpg", "mpeg"),
    IMAGE("png", "jpg", "jpeg", "gif", "webp", "svg", "tif", "tiff", "bmp", "heic", "raw", "cr2", "cr3", "nef", "arw", "dng",
            "psd", "exr"),
    AUDIO("wav", "mp3", "flac", "aac", "aif", "aiff", "ogg", "m4a"),
    ARCHIVE("zip", "tar", "gz", "tgz", "bz2", "xz", "7z", "rar", "zst", "iso"),
    DATA("xls", "xlsx", "csv", "tsv", "ods", "parquet"),
    DOCUMENT("txt", "md", "pdf", "doc", "docx", "ppt", "pptx", "rtf", "odt", "pages", "log"),
    CODE("js", "ts", "tsx", "jsx", "py", "java", "go", "rs", "c", "cpp", "h", "sh", "json", "yml", "yaml", "xml", "sql",
            "html", "css"),
    /** Every other extension, files without one, and files not scanned since extensions were recorded. */
    OTHER;

    private static final int MAX_EXTENSION = 16;
    private static final Map<String, FileCategory> BY_EXTENSION = Arrays.stream(values())
            .flatMap(category -> category.extensions.stream().map(extension -> Map.entry(extension, category)))
            .collect(Collectors.toUnmodifiableMap(Map.Entry::getKey, Map.Entry::getValue));

    private final List<String> extensions;

    FileCategory(String... extensions) { this.extensions = List.of(extensions); }

    public List<String> extensions() { return extensions; }

    public static Set<String> knownExtensions() { return BY_EXTENSION.keySet(); }

    public static FileCategory of(String extension) {
        return extension == null ? OTHER : BY_EXTENSION.getOrDefault(extension, OTHER);
    }

    /** The lower-case extension without its dot, or an empty string for names such as {@code README} and {@code .bashrc}. */
    public static String extensionOf(String fileName) {
        int dot = fileName.lastIndexOf('.');
        if (dot <= 0) return "";
        String extension = fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
        return extension.length() <= MAX_EXTENSION && extension.matches("[a-z0-9_-]+") ? extension : "";
    }
}
