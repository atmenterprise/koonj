package uk.appsthatmatter.koonj.server.service;

import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import uk.appsthatmatter.koonj.server.entity.Compression;

import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;
import java.util.zip.GZIPOutputStream;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;
import java.util.zip.ZipOutputStream;

/** Packs files into one compressed file and reads them back, always as streams. */
final class BundleCodec {
    private static final int CHUNK = 64 * 1024;

    private BundleCodec() {}

    /** A file to pack. {@code name} is its path inside the packed file. */
    record Entry(String name, String path, long size, Instant modified) {}

    @FunctionalInterface
    interface Opener { InputStream open(Entry entry) throws IOException; }

    @FunctionalInterface
    interface Reader { void read(String name, InputStream content) throws IOException; }

    /**
     * The packed file as a stream that compresses as it is read, so nothing is staged on disk. The same entries with
     * the same contents always give the same bytes.
     */
    static final class PackingStream extends InputStream {
        private final Iterator<Entry> entries;
        private final Opener opener;
        private final Packer packer;
        private final Output buffer = new Output();
        private final byte[] chunk = new byte[CHUNK];
        private final Map<String, String> checksums = new LinkedHashMap<>();
        private int position;
        private Entry entry;
        private InputStream content;
        private MessageDigest digest;
        private long read;
        private boolean finished;

        PackingStream(Compression format, List<Entry> entries, Opener opener) throws IOException {
            this.entries = entries.iterator();
            this.opener = opener;
            this.packer = format == Compression.ZIP ? new ZipPacker(buffer) : new TarPacker(buffer);
        }

        /** SHA-256 of each packed file by its name in the packed file. Complete once the stream has ended. */
        Map<String, String> checksums() { return checksums; }

        @Override
        public int read() throws IOException {
            return fill() ? buffer.array()[position++] & 0xff : -1;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            if (length == 0) return 0;
            if (!fill()) return -1;
            int count = Math.min(length, buffer.size() - position);
            System.arraycopy(buffer.array(), position, bytes, offset, count);
            position += count;
            return count;
        }

        private boolean fill() throws IOException {
            if (position < buffer.size()) return true;
            buffer.reset();
            position = 0;
            while (buffer.size() == 0 && !finished) step();
            return buffer.size() > 0;
        }

        private void step() throws IOException {
            if (entry == null) {
                if (!entries.hasNext()) {
                    packer.finish();
                    finished = true;
                    return;
                }
                entry = entries.next();
                content = opener.open(entry);
                digest = FileTransferService.sha256();
                read = 0;
                packer.begin(entry);
                return;
            }
            int count = content.read(chunk);
            if (count >= 0) {
                read += count;
                if (read > entry.size()) throw changed();
                digest.update(chunk, 0, count);
                packer.write(chunk, count);
                return;
            }
            if (read != entry.size()) throw changed();
            packer.end();
            checksums.put(entry.name(), HexFormat.of().formatHex(digest.digest()));
            content.close();
            content = null;
            entry = null;
        }

        private IOException changed() { return new IOException("Source changed during archive: " + entry.path()); }

        @Override
        public void close() throws IOException {
            packer.release();
            if (content != null) content.close();
        }
    }

    /** Reads every file of a packed file in order. Closing the content given to {@code reader} has no effect. */
    static void unpack(Compression format, InputStream packed, Reader reader) throws IOException {
        // Closing the readers frees native memory. The caller still owns the packed stream.
        if (format == Compression.ZIP) {
            try (var zip = new ZipInputStream(unclosed(packed), StandardCharsets.UTF_8)) {
                for (ZipEntry entry = zip.getNextEntry(); entry != null; entry = zip.getNextEntry()) {
                    if (!entry.isDirectory()) reader.read(entry.getName(), unclosed(zip));
                }
            }
        } else {
            try (var tar = new TarArchiveInputStream(new GZIPInputStream(unclosed(packed), CHUNK), StandardCharsets.UTF_8.name())) {
                for (TarArchiveEntry entry = tar.getNextEntry(); entry != null; entry = tar.getNextEntry()) {
                    if (entry.isDirectory()) continue;
                    if (!entry.isFile()) throw new IOException("The compressed file contains a link or special file");
                    reader.read(entry.getName(), unclosed(tar));
                }
            }
        }
    }

    private static InputStream unclosed(InputStream stream) {
        return new FilterInputStream(stream) {
            @Override public int read(byte[] bytes, int offset, int length) throws IOException { return in.read(bytes, offset, length); }
            @Override public void close() {}
        };
    }

    private static final class Output extends ByteArrayOutputStream {
        byte[] array() { return buf; }
    }

    private interface Packer {
        void begin(Entry entry) throws IOException;
        void write(byte[] bytes, int count) throws IOException;
        void end() throws IOException;
        void finish() throws IOException;
        /** Frees native memory without completing the file. */
        void release();
    }

    private static FileTime time(Entry entry) {
        return FileTime.from(entry.modified() == null ? Instant.EPOCH : entry.modified().truncatedTo(ChronoUnit.SECONDS));
    }

    private static final class ZipPacker extends ZipOutputStream implements Packer {
        ZipPacker(OutputStream out) { super(out, StandardCharsets.UTF_8); }

        @Override
        public void begin(Entry entry) throws IOException {
            var item = new ZipEntry(entry.name());
            item.setLastModifiedTime(time(entry));
            putNextEntry(item);
        }

        @Override public void write(byte[] bytes, int count) throws IOException { write(bytes, 0, count); }
        @Override public void end() throws IOException { closeEntry(); }
        @Override public void release() { def.end(); }
    }

    private static final class TarPacker implements Packer {
        private static final class Gzip extends GZIPOutputStream {
            Gzip(OutputStream out) throws IOException { super(out, CHUNK); }
            void release() { def.end(); }
        }

        private final Gzip gzip;
        private final TarArchiveOutputStream tar;

        TarPacker(OutputStream out) throws IOException {
            gzip = new Gzip(out);
            tar = new TarArchiveOutputStream(gzip, StandardCharsets.UTF_8.name());
            tar.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            tar.setBigNumberMode(TarArchiveOutputStream.BIGNUMBER_POSIX);
            tar.setAddPaxHeadersForNonAsciiNames(true);
        }

        @Override
        public void begin(Entry entry) throws IOException {
            var item = new TarArchiveEntry(entry.name());
            item.setSize(entry.size());
            item.setModTime(time(entry));
            tar.putArchiveEntry(item);
        }

        @Override public void write(byte[] bytes, int count) throws IOException { tar.write(bytes, 0, count); }
        @Override public void end() throws IOException { tar.closeArchiveEntry(); }
        @Override public void finish() throws IOException { tar.finish(); gzip.finish(); }
        @Override public void release() { gzip.release(); }
    }
}
