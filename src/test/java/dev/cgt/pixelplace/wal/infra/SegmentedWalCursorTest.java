package dev.cgt.pixelplace.wal.infra;

import dev.cgt.pixelplace.measurement.Measurements;
import dev.cgt.pixelplace.wal.application.WalRecordParser;
import dev.cgt.pixelplace.wal.application.WalRetentionResult;
import dev.cgt.pixelplace.wal.domain.WalRecord;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.stream.LongStream;

import static dev.cgt.pixelplace.wal.infra.WalStorageTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

/** 실제 JSONL의 파싱 횟수와 reader 시작 바이트로 commit 경계 전후 검증 */
class SegmentedWalCursorTest {
    @TempDir Path directory;

    @Test
    void capturedTailBecomesSeekableOnlyAfterCommitAndSurvivesOwnedAppends() throws Exception {
        Path wal = directory.resolve("wal");
        var parser = new CountingParser();
        try (var storage = observed(wal, 4L << 20, parser)) {
            records(wal, LongStream.rangeClosed(1, 4096).toArray());
            long offset = Files.size(wal);
            assertEquals(4096, storage.readAfter(0).records().size());
            storage.appendBatchAndFsync(List.of(record(4097), record(4098), record(4099)));
            parser.count = 0;
            var cold = storage.readAfter(4096);
            assertEquals(4099, parser.count);
            assertEquals(List.of(record(4097), record(4098), record(4099)), cold.records());

            // 다른 조회가 후보를 교체했어도 실제 commit target만 재구성. 이후의 과거 통지는 역행 금지
            assertEquals(WalRetentionResult.completed(0), storage.deleteCommittedPrefix(4096));
            storage.deleteCommittedPrefix(4000);
            parser.count = 0;
            clearInvocations(storage);
            assertEquals(cold, storage.readAfter(4096));
            verify(storage).openReader(wal, offset);
            assertEquals(3, parser.count);
            System.out.printf("WAL_READ checkpoint=4096 offset=%d coldParsed=4099 warmParsed=%d tail=%d%n",
                    offset, parser.count, cold.walLastEventSeq());
            parser.count = 0;
            assertEquals(WalRetentionResult.completed(0), storage.deleteCommittedPrefix(4099));
            assertEquals(0, parser.count);
            storage.appendAndFsync(record(4100));
            assertEquals(List.of(record(4100)), storage.readAfter(4099).records());
            assertEquals(1, parser.count);
        }
    }

    @Test
    void partialCheckpointUsesPhysicalUtf8AndMixedLegacyLineEndings() throws Exception {
        Path wal = directory.resolve("legacy");
        String prefix = legacyLine(2) + "\r" + legacyLine(5) + "\r\n";
        long offset = prefix.getBytes(StandardCharsets.UTF_8).length;
        assertTrue(offset > prefix.length());
        var parser = new CountingParser();
        try (var storage = observed(wal, 4L << 20, parser)) {
            Path crossing = storage.segmentPath(1);
            Path active = storage.segmentPath(2);
            records(wal, 1);
            byte[] bytes = (prefix + legacyLine(9) + "\n").getBytes(StandardCharsets.UTF_8);
            Files.write(crossing, bytes);
            records(active, 14);
            var recovered = storage.readAfter(5);
            storage.prepareForRecovery(recovered);
            parser.count = 0;
            clearInvocations(storage);
            assertEquals(recovered, storage.readAfter(5));
            assertEquals(List.of(record(9), record(14)), recovered.records());
            verify(storage).openReader(crossing, offset);
            assertEquals(2, parser.count);
            assertEquals(WalRetentionResult.completed(1), storage.deleteCommittedPrefix(5));
            assertEquals(2, parser.count);
            assertFalse(Files.exists(wal));
            assertArrayEquals(bytes, Files.readAllBytes(crossing));
            assertTrue(Files.exists(active));
            assertEquals(recovered, storage.readAfter(5));
            assertEquals(4, parser.count);
        }
    }

    @Test
    void committingCapturedEofAfterRotationDeletesOnlyClosedPrefixWithoutParsing() throws Exception {
        Path wal = directory.resolve("rotate");
        var parser = new CountingParser();
        try (var storage = observed(wal, 1, parser)) {
            records(wal, LongStream.rangeClosed(1, 4096).toArray());
            var second = storage.segmentPath(1);
            records(second, 4097, 4098);
            var capture = storage.readAfter(0);
            assertEquals(4098, capture.walLastEventSeq());
            // 기존 파일 채택 후 다음 세그먼트에 새 WAL이 생긴 뒤 이전 capture의 commit 도착
            storage.appendAndFsync(record(4099));
            assertEquals(3, storage.inspectFiles().size());
            parser.count = 0;
            clearInvocations(storage);
            assertEquals(WalRetentionResult.completed(2), storage.deleteCommittedPrefix(4098));
            verify(storage, never()).openReader(any(), anyLong());
            assertEquals(0, parser.count);
            System.out.println("WAL_RETENTION checkpoint=4098 deleted=2 parsed=" + parser.count);
            assertFalse(Files.exists(wal));
            assertFalse(Files.exists(second));
            assertEquals(List.of(record(4099)), storage.readAfter(4098).records());
            Path successor = storage.segmentPath(2);
            verify(storage).openReader(successor, 0);
            assertEquals(1, parser.count);
        }
    }

    @Test
    void changedClosedPrefixForcesFullValidationBeforeReadOrDeletion() throws Exception {
        for (boolean cleanup : List.of(false, true)) {
            Path wal = directory.resolve("bad-" + cleanup);
            try (var storage = observed(wal, 1, new CountingParser())) {
                records(wal, 2);
                records(storage.segmentPath(1), 5, 9);
                var scan = storage.readAfter(5);
                storage.prepareForRecovery(scan);
                byte[] changed = Files.readAllBytes(wal);
                changed[0] = '!';
                Files.write(wal, changed);
                // 동일 길이 손상도 마지막 수정 시각의 변화로 증명 만료
                Files.setLastModifiedTime(wal, java.nio.file.attribute.FileTime.fromMillis(1_600_000_000_000L));
                assertThrows(IllegalArgumentException.class, () -> {
                    if (cleanup) storage.deleteCommittedPrefix(9);
                    else storage.readAfter(5);
                });
                assertTrue(Files.exists(wal));
                assertThrows(IllegalStateException.class, () -> storage.readAfter(0));
            }
        }
    }

    private SegmentedWalStorage observed(Path wal, long segmentBytes, CountingParser parser) {
        return spy(new SegmentedWalStorage(properties(wal, segmentBytes),
                parser, CODEC, Measurements.disabled(), new TestWalFileDurability()));
    }

    private String legacyLine(long seq) {
        String line = new String(CODEC.serializeLine(record(seq)), StandardCharsets.UTF_8).stripTrailing();
        return line.replace("{", "{\"메모\":\"한글\", ");
    }

    private static final class CountingParser extends WalRecordParser {
        int count;
        CountingParser() { super(MAPPER); }
        @Override public WalRecord parseLine(String line, long lineNumber) {
            count++;
            return super.parseLine(line, lineNumber);
        }
    }
}
