package dev.cgt.pixelplace.wal.infra;

import dev.cgt.pixelplace.measurement.Measurements;
import dev.cgt.pixelplace.wal.application.WalRecordJsonCodec;
import dev.cgt.pixelplace.wal.application.WalRecordParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer;
import org.springframework.boot.test.context.runner.ApplicationContextRunner;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.env.SystemEnvironmentPropertySource;

import java.io.BufferedOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;

import static dev.cgt.pixelplace.wal.infra.WalStorageTestSupport.CODEC;
import static dev.cgt.pixelplace.wal.infra.WalStorageTestSupport.PARSER;
import static dev.cgt.pixelplace.wal.infra.WalStorageTestSupport.record;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 설정 실패의 startup 차단과 외부 property 변경으로 인한 파일군 이동 방지 검증 */
class SegmentedWalConfigurationTest {
    @TempDir Path directory;
    private final ApplicationContextRunner runner = new ApplicationContextRunner().withUserConfiguration(Binding.class);

    @Test
    void defaultsAndCustomPositiveSizeBindWithoutCreatingFiles() {
        runner.run(context -> {
            assertNull(context.getStartupFailure());
            WalProperties defaults = context.getBean(WalProperties.class);
            assertEquals(Path.of("G:/pixel-place-wal/runtime/pixel-place.wal"), defaults.getActiveFile());
            assertEquals(4_194_304L, defaults.getMaxSegmentBytes());
        });
        runner.withPropertyValues("pixel-place.wal.max-segment-bytes=1", "pixel-place.wal.active-file=" + directory.resolve("missing/wal"))
                .run(context -> {
                    assertNull(context.getStartupFailure());
                    assertEquals(1L, context.getBean(WalProperties.class).getMaxSegmentBytes());
                    assertFalse(Files.exists(directory.resolve("missing")));
                });
    }

    @Test
    void applicationYamlUsesEnvironmentFileAndHonorsExplicitSpringOverrides() {
        Path envFile = directory.resolve("env.wal");
        Path explicitFile = directory.resolve("explicit.wal");
        var configured = runner.withPropertyValues("spring.config.location=classpath:/application.yml", "spring.config.import=")
                .withInitializer(context -> {
                    String source = StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME;
                    context.getEnvironment().getPropertySources().replace(source,
                            new SystemEnvironmentPropertySource(source, Map.of("PIXEL_PLACE_WAL_ACTIVE_FILE", envFile.toString())));
                    new ConfigDataApplicationContextInitializer().initialize(context);
                });
        configured.run(context -> {
            var properties = context.getBean(WalProperties.class);
            assertEquals(envFile, properties.getActiveFile());
            assertEquals(4_194_304L, properties.getMaxSegmentBytes());
        });
        configured.withPropertyValues("pixel-place.wal.active-file=" + explicitFile, "pixel-place.wal.max-segment-bytes=8192")
                .run(context -> {
                    var properties = context.getBean(WalProperties.class);
                    assertEquals(explicitFile, properties.getActiveFile());
                    assertEquals(8192L, properties.getMaxSegmentBytes());
                });
    }

    @Test
    void inheritedSegmentResumesAtCheckpointAndRotatesOnNextWrite() throws Exception {
        Path wal = directory.resolve("pixel-place.wal");
        long bytes = 0;
        long tail = 0;
        long lastRecordOffset = 0;
        // 종전 32 MiB 한도에서는 회전하지 않던 단일 파일을 실제 JSONL 레코드로 구성
        try (var out = new BufferedOutputStream(Files.newOutputStream(wal))) {
            while (bytes <= 4_194_304L) {
                byte[] line = CODEC.serializeLine(record(++tail));
                lastRecordOffset = bytes;
                out.write(line);
                bytes += line.length;
            }
        }
        byte[] original = Files.readAllBytes(wal);
        var defaults = new WalProperties();
        defaults.setActiveFile(wal);
        try (var storage = spy(new SegmentedWalStorage(defaults, PARSER, CODEC, Measurements.disabled(), new TestWalFileDurability()))) {
            long checkpoint = tail - 1;
            var replay = storage.readAfter(checkpoint);
            assertEquals(List.of(record(tail)), replay.records());
            storage.prepareForRecovery(replay);
            clearInvocations(storage);
            assertEquals(replay, storage.readAfter(checkpoint));
            verify(storage).openReader(wal, lastRecordOffset);
            Path next = storage.segmentPath(1);
            assertFalse(Files.exists(next));

            storage.appendAndFsync(record(tail + 1));
            assertArrayEquals(original, Files.readAllBytes(wal));
            assertArrayEquals(CODEC.serializeLine(record(tail + 1)), Files.readAllBytes(next));
            assertEquals(List.of(record(tail), record(tail + 1)), storage.readAfter(checkpoint).records());
        }
    }

    @ParameterizedTest
    @ValueSource(strings={"", " ", "0", "-1", "9223372036854775808", "size"})
    void invalidSizeFailsStartupWithoutFallback(String value) {
        runner.withPropertyValues("pixel-place.wal.max-segment-bytes=" + value)
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test
    void nullEmptyAndRootPathsAreRejectedWithoutIo() {
        for (Path path : new Path[]{null, Path.of(""), directory.toAbsolutePath().getRoot()}) {
            WalProperties properties = new WalProperties();
            properties.setActiveFile(path);
            assertThrows(IllegalArgumentException.class, properties::validate);
            assertThrows(IllegalArgumentException.class, () -> new SegmentedWalStorage(properties, mock(WalRecordParser.class), mock(WalRecordJsonCodec.class), dev.cgt.pixelplace.measurement.Measurements.disabled(), new dev.cgt.pixelplace.wal.infra.TestWalFileDurability()));
        }
        runner.withPropertyValues("pixel-place.wal.active-file=")
                .run(context -> assertNotNull(context.getStartupFailure()));
    }

    @Test
    void constructorFreezesNormalizedPathWithoutFileAccess() {
        WalProperties properties = new WalProperties();
        Path input = directory.resolve("missing/../custom/wal");
        properties.setActiveFile(input);
        SegmentedWalStorage storage = new SegmentedWalStorage(properties, mock(WalRecordParser.class), mock(WalRecordJsonCodec.class), dev.cgt.pixelplace.measurement.Measurements.disabled(), new dev.cgt.pixelplace.wal.infra.TestWalFileDurability());
        properties.setActiveFile(directory.resolve("other"));
        properties.setMaxSegmentBytes(1);
        assertEquals(input.toAbsolutePath().normalize(), storage.segmentPath(0));
        assertFalse(Files.exists(directory.resolve("custom")));
    }

    @Configuration(proxyBeanMethods=false)
    @EnableConfigurationProperties(WalProperties.class)
    static class Binding { }
}
