package uk.appsthatmatter.koonj.server.service;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.EnumSource;
import uk.appsthatmatter.koonj.server.entity.Compression;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Random;

import static org.assertj.core.api.Assertions.*;

class BundleCodecTest {
    private final Map<String, byte[]> contents = new LinkedHashMap<>();

    private BundleCodec.PackingStream packing(Compression format) throws IOException {
        var entries = contents.entrySet().stream().map(item -> new BundleCodec.Entry(item.getKey(), item.getKey(),
                item.getValue().length, Instant.parse("2024-02-03T04:05:06.789Z"))).toList();
        return new BundleCodec.PackingStream(format, entries, entry -> new ByteArrayInputStream(contents.get(entry.path())));
    }

    @ParameterizedTest
    @EnumSource(Compression.class)
    void roundTripsLongUnicodeAndEmptyFilesAsIdenticalBytes(Compression format) throws IOException {
        byte[] random = new byte[300_000];
        new Random(1).nextBytes(random);
        contents.put("a/empty", new byte[0]);
        contents.put("a/" + "long".repeat(60) + "/größe 文件.bin", random);
        contents.put("a/zeros", new byte[1_000_000]);

        byte[] packed;
        try (var stream = packing(format)) {
            packed = stream.readAllBytes();
            assertThat(stream.checksums()).containsOnlyKeys(contents.keySet());
        }
        assertThat(packed.length).isLessThan(400_000);
        try (var again = packing(format)) {
            assertThat(again.readAllBytes()).isEqualTo(packed);
        }
        var unpacked = new LinkedHashMap<String, byte[]>();
        BundleCodec.unpack(format, new ByteArrayInputStream(packed), (name, content) -> {
            unpacked.put(name, content.readAllBytes());
            content.close();
        });
        assertThat(unpacked).containsOnlyKeys(contents.keySet());
        unpacked.forEach((name, bytes) -> assertThat(bytes).as(name).isEqualTo(contents.get(name)));
    }

    @ParameterizedTest
    @EnumSource(Compression.class)
    void failsWhenAFileIsNotAsLongAsItWas(Compression format) throws IOException {
        for (long size : new long[] {3, 5}) {
            var entry = new BundleCodec.Entry("a", "a", size, null);
            try (var stream = new BundleCodec.PackingStream(format, List.of(entry), ignored -> new ByteArrayInputStream(new byte[4]))) {
                assertThatIOException().isThrownBy(stream::readAllBytes).withMessageContaining("changed during archive");
            }
        }
    }

    @Test
    void namesPackedFilesBesideTheirOriginals() {
        assertThat(Compression.ZIP.bundlePath("docs/2019/")).isEqualTo("docs/2019.zip");
        assertThat(Compression.TAR_GZ.bundlePath("big.log")).isEqualTo("big.log.tar.gz");
        assertThat(Compression.ofPath("docs/2019.tar.gz")).isEqualTo(Compression.TAR_GZ);
        assertThat(Compression.ofPath("docs/report")).isNull();
        assertThat(FileTransferService.extractionRoot("docs/2019.zip", "moved/x.zip")).isEqualTo("moved/2019");
    }
}
