package dev.cgt.pixelplace.wal.infra;

import dev.cgt.pixelplace.wal.application.WalRecordJsonCodec;
import dev.cgt.pixelplace.measurement.PixelMeasurement;
import dev.cgt.pixelplace.wal.application.WalRecordParser;
import dev.cgt.pixelplace.wal.application.WalReplayBatch;
import dev.cgt.pixelplace.wal.application.WalRetentionResult;
import dev.cgt.pixelplace.wal.application.WalSegmentRetention;
import dev.cgt.pixelplace.wal.domain.WalRecord;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.BufferedReader;
import java.io.BufferedInputStream;
import java.io.Closeable;
import java.nio.channels.Channels;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * 하나의 WAL 파일군의 상태·파일 작업 직렬화 소유자
 * 번호는 파일 순서만 표현하며 eventSeq·DB checkpoint를 대신하지 않음
 * 생성 시 I/O 없이 경로·크기를 고정하고 실제 작업의 실패는 같은 instance의 재시도 차단
 */
@Component
public class SegmentedWalStorage implements AutoCloseable, WalSegmentRetention {
    private static final Logger log = LoggerFactory.getLogger(SegmentedWalStorage.class);
    private final Path basePath;
    private final PixelMeasurement measurement;
    private final long maxSegmentBytes;
    private final WalRecordParser parser;
    private final WalRecordJsonCodec codec;
    private final WalFileDurability durability;
    private WalFileDurability.DirectoryProof preparedDirectory;
    private ScanResult recoveryScan;
    // 전체 검증 또는 이 writer의 성공한 append로 증명된 파일군. 읽기 후보는 commit 전까지 seek를 허가하지 않음
    private final Map<Long, FileStamp> verifiedFiles = new HashMap<>();
    private Position candidate;
    private Position confirmed;
    private long highestConfirmed;
    private boolean poisoned;
    private boolean closed;
    private FileChannel channel;
    private SegmentFile active;
    private long durableTail;

    public SegmentedWalStorage(WalProperties properties, WalRecordParser parser, WalRecordJsonCodec codec,
                               PixelMeasurement measurement, WalFileDurability durability) {
        properties.validate();
        this.basePath = properties.normalizedBasePath();
        this.maxSegmentBytes = properties.getMaxSegmentBytes();
        this.parser = Objects.requireNonNull(parser);
        this.codec = Objects.requireNonNull(codec);
        this.measurement = Objects.requireNonNull(measurement);
        this.durability = Objects.requireNonNull(durability);
    }

    // namespace 밖 항목은 attributes조차 읽지 않으며 canonical 연속 suffix만 채택
    synchronized List<SegmentFile> inspectFiles() {
        requireUsable();
        try {
            validateActive();
            return inspect();
        } catch (IOException | RuntimeException exception) {
            throw fail(exception);
        } catch (Error error) {
            throw fail(error);
        }
    }

    /** 확정된 같은 checkpoint의 검증된 prefix만 건너뛰고 실제 tail까지 읽음 */
    public synchronized WalReplayBatch readAfter(long checkpoint) {
        requireUsable();
        if (checkpoint < 0) {
            // 호출 입력 오류는 파일 접근·고장 전환 전에 거부
            throw new IllegalArgumentException("WAL checkpoint must not be negative");
        }
        try {
            validateActive();
            FileSet files = inspectForScan();
            Position start = confirmed != null && confirmed.seq() == checkpoint ? confirmed : null;
            ScanResult result = scan(files, checkpoint, start, true);
            recoveryScan = result;
            candidate = result.tail();
            return result.batch();
        } catch (IOException | RuntimeException exception) {
            throw fail(exception);
        } catch (Error error) {
            throw fail(error);
        }
    }

    /** 같은 storage의 최근 성공 scan 한 번만 복구에 채택. 대응 오류는 I/O·poison 이전 거부 */
    public synchronized void prepareForRecovery(WalReplayBatch validatedBatch) {
        requireUsable();
        if (validatedBatch == null || recoveryScan == null || recoveryScan.batch() != validatedBatch) {
            throw new IllegalArgumentException("Recovery requires this storage's current unconsumed scan batch");
        }
        ScanResult accepted = recoveryScan;
        recoveryScan = null;
        try {
            boolean newlyPrepared = ensurePreparedDirectory();
            List<SegmentFile> current = inspect();
            if (!current.equals(accepted.source().files())) {
                throw new IOException("Scanned WAL file set changed before recovery preparation");
            }
            for (FileStamp stamp : accepted.source().stamps()) {
                if (!stamp.equals(fileStamp(stamp.path()))) throw new IOException("Scanned WAL identity or attributes changed");
            }
            for (FileStamp stamp : accepted.source().stamps()) {
                measuredIo(PixelMeasurement.Operation.recovery_file_sync, () -> {
                    durability.syncRecoveredFile(stamp.path()); return null;
                });
            }
            if (!current.isEmpty() || !newlyPrepared) syncDirectory();
            durableTail = validatedBatch.walLastEventSeq();
            // 이 batch의 checkpoint는 startup DB view에서 확인됐고 모든 R/S까지 성공한 상태
            publish(accepted.checkpoint(), accepted.match());
        } catch (IOException | RuntimeException | Error failure) {
            // 어떤 파일 R/close나 마지막 S라도 실패하면 뒤 파일·memory·READY로 진행 불가
            throw fail(failure);
        }
    }

    private boolean ensurePreparedDirectory() throws IOException {
        if (preparedDirectory == null) {
            preparedDirectory = durability.prepareDirectory(basePath.getParent());
            return true;
        }
        durability.verifyDirectory(preparedDirectory);
        return false;
    }

    private void syncDirectory() throws IOException {
        measuredIo(PixelMeasurement.Operation.directory_sync, () -> {
            durability.syncDirectory(preparedDirectory); return null;
        });
    }

    /** commit 통지 또는 재확인의 경계까지만 닫힌 prefix 삭제. 캐시 부재 시 먼저 전체 내용 검증 */
    @Override
    public synchronized WalRetentionResult deleteCommittedPrefix(long confirmedCheckpoint) {
        requireUsable();
        if (confirmedCheckpoint <= 0) {
            // 잘못된 호출은 파일 접근·고장 전환 이전에 거부
            throw new IllegalArgumentException("Confirmed WAL checkpoint must be positive");
        }
        try {
            validateActive();
            recoveryScan = null;
            List<SegmentFile> eligible = measuredIo(PixelMeasurement.Operation.retention_scan,
                    () -> deletionCandidates(confirmedCheckpoint));
            ensurePreparedDirectory();
            int deleted = 0;
            for (SegmentFile segment : eligible) {
                WalRetentionResult.DelayKind delay = deleteAndSynchronize(segment);
                if (delay != null) return WalRetentionResult.delayed(deleted, segment.number(), delay);
                deleted++;
            }
            return WalRetentionResult.completed(deleted);
        } catch (IOException | RuntimeException | Error failure) {
            // 필수 Q/S 실패도 고장 처리. 이미 삭제된 prefix·DB commit은 복원하지 않음
            throw fail(failure);
        }
    }

    private List<SegmentFile> deletionCandidates(long checkpoint) throws IOException {
        FileSet source = inspectForScan();
        long lastEligible = confirmedPrefix(source, checkpoint);
        List<SegmentFile> files = source.files();
        // 빈 최신 파일이 있으면 바로 전 파일에 실제 tail이 있으므로 둘 다 보존
        int protectedIndex = files.size() - (files.getLast().size() == 0 ? 2 : 1);
        return files.subList(0, protectedIndex).stream().takeWhile(file -> file.number() <= lastEligible).toList();
    }

    private long confirmedPrefix(FileSet files, long checkpoint) throws IOException {
        Position boundary = confirmed != null && confirmed.seq() == checkpoint ? confirmed : candidate;
        if (boundary != null && boundary.seq() == checkpoint) {
            publish(checkpoint, boundary);
            FileStamp file = verifiedFiles.get(boundary.segment());
            // 해당 EOF 파일이 이미 삭제됐으면 남은 suffix에는 그 이하의 파일이 없음
            return file != null && file.size() == boundary.offset() ? boundary.segment() : boundary.segment() - 1;
        }
        ScanResult full = scan(files, checkpoint, null, false);
        if (full.batch().walLastEventSeq() < checkpoint) {
            throw new IllegalStateException("Confirmed checkpoint exceeds actual WAL tail");
        }
        publish(checkpoint, full.match());
        return full.lastComplete();
    }

    private void publish(long checkpoint, Position position) {
        if (checkpoint >= highestConfirmed) {
            highestConfirmed = checkpoint;
            confirmed = position;
        }
    }

    private WalRetentionResult.DelayKind deleteAndSynchronize(SegmentFile segment) throws IOException {
        Path file = segment.path();
        Throwable deletionFailure = null;
        try { deleteFile(file); }
        catch (IOException | SecurityException delayed) { deletionFailure = delayed; }

        WalFileDurability.NameObservation before = durability.queryName(file, preparedDirectory);
        Throwable failure = before.failure();
        if (!before.parentSafe()) {
            // 다른 부모를 동기화해 원래 이름의 내구성이 확보됐다고 판단하면 안 됨
            WalIo.rethrow(WalIo.combine(deletionFailure, WalIo.combine(failure,
                    new IOException("WAL deletion parent identity is uncertain"))));
        }
        if (before.state() == WalFileDurability.NameState.UNKNOWN && failure == null) {
            failure = new IOException("WAL name before directory sync is uncertain");
        }
        try { syncDirectory(); }
        catch (IOException | RuntimeException | Error syncFailure) {
            // 안전한 부모의 S는 Q 불명이어도 시도하며 최초 삭제/Q 원인을 보존
            WalIo.rethrow(WalIo.combine(WalIo.combine(deletionFailure, failure), syncFailure));
        }
        WalFileDurability.NameObservation after = durability.queryName(file, preparedDirectory);
        failure = WalIo.combine(failure, after.failure());
        if (!after.parentSafe() || after.state() == WalFileDurability.NameState.UNKNOWN
                || before.state() != after.state()
                || (deletionFailure == null && before.state() != WalFileDurability.NameState.ABSENT)) {
            failure = WalIo.combine(failure, new IOException("WAL deletion name state is not durably settled"));
        }
        if (failure != null) WalIo.rethrow(WalIo.combine(deletionFailure, failure));
        if (after.state() == WalFileDurability.NameState.ABSENT) verifiedFiles.remove(segment.number());
        if (deletionFailure instanceof SecurityException) return WalRetentionResult.DelayKind.SECURITY;
        return deletionFailure == null ? null : WalRetentionResult.DelayKind.IO;
    }

    /** 단건도 동일 batch 저장 알고리즘 사용. 물리 size와 durable tail의 전진 시점 분리 */
    public synchronized void appendAndFsync(WalRecord record) {
        measurement.observe(PixelMeasurement.Operation.storage_append,
                () -> appendWithinMonitor(java.util.Collections.singletonList(record), false));
    }

    /** 전체 직렬화·순서 검증 후 파일별 force. 일부 durable prefix도 batch 성공으로 반환 금지 */
    public synchronized void appendBatchAndFsync(List<WalRecord> records) {
        measurement.observe(PixelMeasurement.Operation.storage_append, () -> appendWithinMonitor(records, true));
    }

    private void appendWithinMonitor(List<WalRecord> input, boolean batch) {
        requireUsable();
        // 정상 개방 상태에서도 순수 입력 실패로 파일 접근하거나 고장 전환하지 않음
        List<WalRecord> records = List.copyOf(Objects.requireNonNull(input, "records must not be null"));
        if (records.isEmpty()) throw new IllegalArgumentException("WAL batch must not be empty");
        List<byte[]> lines = new ArrayList<>(records.size());
        long previous = 0;
        for (WalRecord record : records) {
            parser.validate(record, lines.size() + 1L);
            if (record.eventSeq() <= previous) throw new IllegalArgumentException("WAL batch eventSeq must increase");
            lines.add(codec.serializeLine(record));
            previous = record.eventSeq();
        }

        ScanResult initial = null;
        if (channel == null) {
            try {
                // scan-only 성공은 writer 초기화가 아님. 실제 첫 기록 직전에 전체 재검증
                initial = measuredIo(PixelMeasurement.Operation.first_write_scan, () -> scan(inspectForScan(), 0, null, false));
            } catch (IOException | RuntimeException | Error failure) {
                throw fail(failure);
            }
        }
        long previousTail = initial == null ? durableTail : initial.batch().walLastEventSeq();
        if (records.getFirst().eventSeq() <= previousTail) {
            // 잘못된 호출은 정상 파일군을 고장 상태로 만들거나 writer를 열지 않음
            throw new IllegalArgumentException("WAL append eventSeq must exceed durable tail");
        }
        try {
            measurement.walStarted(batch, records.size());
            recoveryScan = null;
            ensurePreparedDirectory();
            if (initial != null) adoptWriter(initial);
            long unforcedTail = durableTail;
            int unforcedRecords = 0;
            for (int i = 0; i < records.size(); i++) {
                byte[] bytes = lines.get(i);
                validateActive();
                long size = active.size();
                if (size > 0 && (size >= maxSegmentBytes || bytes.length > maxSegmentBytes - size)) {
                    if (unforcedTail != durableTail) {
                        measuredForce(PixelMeasurement.Operation.record_force, unforcedRecords);
                        durableTail = unforcedTail;
                        unforcedRecords = 0;
                    }
                    rotate();
                }
                channel.position(active.size());
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    if (channel.write(buffer) <= 0) {
                        // 진행 없는 write는 재시도로 숨기지 않고 파일 실패 처리
                        throw new IOException("WAL write made no progress");
                    }
                }
                active = new SegmentFile(active.number(), active.path(), Math.addExact(active.size(), bytes.length));
                unforcedTail = records.get(i).eventSeq();
                unforcedRecords++;
            }
            if (unforcedTail != durableTail) {
                measuredForce(PixelMeasurement.Operation.record_force, unforcedRecords);
                durableTail = unforcedTail;
            }
            rememberWrittenFile();
            measurement.walCompleted(records.size());
        } catch (IOException | RuntimeException | Error failure) {
            throw fail(failure);
        }
    }

    private void adoptWriter(ScanResult initial) throws IOException {
        SegmentFile candidate;
        if (initial.source().files().isEmpty()) {
            // 기존 경로 충돌은 실패. 번호를 우회하거나 기존 파일을 덮어쓰지 않음
            channel = openFileChannel(basePath, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE);
            candidate = new SegmentFile(0, basePath, 0);
            measuredForce(PixelMeasurement.Operation.empty_force, 0);
        } else {
            candidate = initial.source().files().getLast();
            channel = openFileChannel(candidate.path(), StandardOpenOption.READ, StandardOpenOption.WRITE);
            measuredForce(PixelMeasurement.Operation.adoption_force, 0);
        }
        // channel 필드가 게시 전 candidate도 소유. force/S 실패 정리에서 빠지면 안 됨
        syncDirectory();
        active = candidate;
        durableTail = initial.batch().walLastEventSeq();
    }

    private void rotate() throws IOException {
        if (active.number() == Long.MAX_VALUE) {
            // 다음 이름이 없으므로 old close·새 파일 생성 이전에 terminal 실패
            throw new IllegalStateException("WAL segment number exhausted");
        }
        long next = active.number() + 1;
        Path nextPath = segmentPath(next);
        channel.close();
        channel = null;
        rememberWrittenFile();
        channel = openFileChannel(nextPath, StandardOpenOption.CREATE_NEW, StandardOpenOption.READ, StandardOpenOption.WRITE);
        // active 게시 전 candidate도 소유하여 empty force 실패 시 반드시 close 시도
        measuredForce(PixelMeasurement.Operation.empty_force, 0);
        syncDirectory();
        active = new SegmentFile(next, nextPath, 0);
        measurement.walRotated();
    }

    private void validateActive() throws IOException {
        if (channel == null) return;
        BasicFileAttributes attributes = readAttributes(active.path());
        if (!attributes.isRegularFile() || attributes.isSymbolicLink()
                || attributes.size() != active.size() || channel.size() != active.size()) {
            // 열린 handle만 검사하면 unlink된 파일에 계속 쓰거나 외부 크기 변조를 놓칠 수 있음
            throw new IllegalStateException("Adopted WAL active changed. segment=" + active.number());
        }
        FileStamp known = verifiedFiles.get(active.number());
        if (known != null && known.size() == active.size() && !Objects.equals(known.modified(), attributes.lastModifiedTime())) {
            invalidatePositions();
        }
    }

    // 이 writer가 force한 길이·수정 시각만 갱신. 기존 파일의 identity는 읽기·정리 때 다시 대조
    private void rememberWrittenFile() throws IOException {
        if (candidate == null && confirmed == null) return;
        FileStamp known = verifiedFiles.get(active.number());
        String identity = known == null ? durability.fileIdentity(active.path()) : known.identity();
        var attributes = readAttributes(active.path());
        if (attributes.size() != active.size()) throw new IOException("WAL size changed after write");
        verifiedFiles.put(active.number(), new FileStamp(active.path(), identity, active.size(), attributes.lastModifiedTime()));
    }

    private FileSet inspectForScan() throws IOException {
        List<SegmentFile> files = inspect();
        List<FileStamp> stamps = new ArrayList<>(files.size());
        boolean same = files.size() == verifiedFiles.size();
        for (SegmentFile file : files) {
            FileStamp stamp = fileStamp(file.path());
            if (stamp.size() != file.size()) throw new IOException("WAL size changed during scan");
            stamps.add(stamp);
            same &= stamp.equals(verifiedFiles.get(file.number()));
        }
        if (!same) invalidatePositions();
        return new FileSet(files, List.copyOf(stamps));
    }

    private void invalidatePositions() {
        candidate = null;
        confirmed = null;
        verifiedFiles.clear();
    }

    /** 단일 Spring 종료 owner. 종료를 먼저 고정해 반복 종료·대기 호출의 재open 차단 */
    @Override
    @PreDestroy
    public synchronized void close() {
        if (closed) return;
        closed = true;
        recoveryScan = null;
        invalidatePositions();
        FileChannel owned = channel;
        channel = null;
        if (owned != null) {
            try {
                owned.close();
            } catch (IOException closeFailure) {
                // 성공 append는 이미 fsync 완료. 비민감 진단만 남기고 종료 유지
                log.warn("WAL storage close failed. kind=IO");
            }
        }
    }

    private ScanResult scan(FileSet source, long checkpoint, Position start, boolean collect) throws IOException {
        recoveryScan = null;
        List<WalRecord> records = new ArrayList<>();
        Position tail = start;
        Position match = start;
        long lastComplete = -1;
        for (int i = 0; i < source.files().size(); i++) {
            SegmentFile file = source.files().get(i);
            FileStamp stamp = source.stamps().get(i);
            long offset = start != null && start.segment() == file.number() ? start.offset() : 0;
            boolean scannedPrefix = start != null && (file.number() < start.segment()
                    || file.number() == start.segment() && offset == file.size());
            if (!scannedPrefix) {
                validateNewline(file);
                long previous = tail == null ? 0 : tail.seq();
                long line = offset == 0 ? 0 : start.line();
                BufferedReader reader = openReader(file.path(), offset);
                ReadEnd read = using(reader, () -> readRecords(reader, file, checkpoint, previous, line,
                        collect ? records : null));
                if (read.line() > line) {
                    tail = new Position(read.seq(), file.number(), file.size(), read.line());
                    if (read.matchLine() > 0) {
                        match = read.seq() == checkpoint ? tail : new Position(checkpoint, file.number(),
                                offsetAfterLine(file.path(), read.matchLine()), read.matchLine());
                    }
                }
                if (!stamp.equals(fileStamp(file.path()))) throw new IOException("WAL file changed during scan");
            }
            if (tail != null && tail.seq() <= checkpoint) lastComplete = file.number();
            verifiedFiles.put(file.number(), stamp);
        }
        return new ScanResult(source, new WalReplayBatch(records, tail == null ? 0 : tail.seq()),
                checkpoint, match, tail, lastComplete);
    }

    // cold scan에서 checkpoint가 파일 중간일 때만 사용. 기존 readLine의 LF·CRLF·CR을 실제 UTF-8 바이트로 계수
    private long offsetAfterLine(Path path, long targetLine) throws IOException {
        var input = new BufferedInputStream(Files.newInputStream(path));
        return using(input, () -> {
            long offset = 0;
            long lines = 0;
            while (lines < targetLine) {
                int value = input.read();
                if (value < 0) throw new IOException("Scanned WAL record boundary disappeared");
                offset++;
                if (value == '\r') {
                    input.mark(1);
                    if (input.read() == '\n') offset++;
                    else input.reset();
                    lines++;
                } else if (value == '\n') {
                    lines++;
                }
            }
            return offset;
        });
    }

    private FileStamp fileStamp(Path path) throws IOException {
        BasicFileAttributes attributes = readAttributes(path);
        return new FileStamp(path, durability.fileIdentity(path), attributes.size(), attributes.lastModifiedTime());
    }

    // 실제 force 호출만 측정. append·회전·monitor 대기를 fsync로 합산하지 않음
    private void measuredForce(PixelMeasurement.Operation operation, int records) throws IOException {
        var scope = measurement.begin(operation); Throwable failure = null;
        try { forceFile(channel, operation); }
        catch (IOException | RuntimeException | Error problem) { failure = problem; throw problem; }
        finally {
            if (operation != PixelMeasurement.Operation.adoption_force) measurement.walForced(records, failure == null);
            measurement.endPreserving(scope, failure == null ? PixelMeasurement.Outcome.success : PixelMeasurement.Outcome.failure, failure);
        }
    }

    private <T> T measuredIo(PixelMeasurement.Operation operation, WalIo.Action<T> action) throws IOException {
        var scope = measurement.begin(operation); Throwable failure = null;
        try { return action.run(); }
        catch (IOException | RuntimeException | Error problem) { failure = problem; throw problem; }
        finally { measurement.endPreserving(scope, failure == null ? PixelMeasurement.Outcome.success : PixelMeasurement.Outcome.failure, failure); }
    }

    private ReadEnd readRecords(BufferedReader reader, SegmentFile file, long checkpoint,
                                long previousTail, long lineNumber, List<WalRecord> records) throws IOException {
        long tail = previousTail;
        long matchLine = 0;
        String line;
        while (true) {
            try {
                line = reader.readLine();
            } catch (java.nio.charset.CharacterCodingException invalidUtf8) {
                // decoder 예외에는 파일 위치가 없으므로 원인 보존과 별개로 segment·읽기 위치 명시
                throw new IOException("Invalid UTF-8 WAL input. segment=" + file.number()
                        + ", nextLineNumber=" + (lineNumber + 1), invalidUtf8);
            }
            if (line == null) break;
            lineNumber++;
            WalRecord record;
            try {
                record = parser.parseLine(line, lineNumber);
            } catch (RuntimeException invalidRecord) {
                // Jackson의 원문 포함 cause/suppressed를 끊고 위치·분류만 외부로 전달
                throw new IllegalArgumentException("Invalid WAL record. segment=" + file.number()
                        + ", lineNumber=" + lineNumber + ", kind=RECORD_VALIDATION");
            }
            if (record.eventSeq() <= tail) {
                throw new IllegalStateException("WAL eventSeq is not strictly increasing. segment="
                        + file.number() + ", lineNumber=" + lineNumber);
            }
            tail = record.eventSeq();
            if (tail == checkpoint) matchLine = lineNumber;
            if (tail > checkpoint && records != null) records.add(record);
        }
        return new ReadEnd(tail, lineNumber, matchLine);
    }

    private void validateNewline(SegmentFile file) throws IOException {
        if (file.size() == 0) return;
        FileChannel temporary = openFileChannel(file.path(), StandardOpenOption.READ);
        using(temporary, () -> {
            ByteBuffer last = ByteBuffer.allocate(1);
            temporary.position(file.size() - 1);
            if (temporary.read(last) != 1 || last.array()[0] != (byte)'\n') {
                // 완전한 JSON도 마지막 newline 없이는 durable record 경계로 채택 금지
                throw new IllegalStateException("WAL is not newline-terminated. segment=" + file.number());
            }
            return null;
        });
    }

    private List<SegmentFile> inspect() throws IOException {
        DirectoryStream<Path> entries;
        try {
            entries = openDirectory(basePath.getParent());
        } catch (NoSuchFileException absentParent) {
            // 명시적 parent 부재만 최초 empty 입력으로 허용. 접근 불가와 구분
            return List.of();
        }
        List<SegmentFile> files = new ArrayList<>();
        String baseName = basePath.getFileName().toString();
        String prefix = baseName + ".seg-";
        using(entries, () -> {
            for (Path entry : entries) {
                String name = entry.getFileName().toString();
                if (!name.equals(baseName) && !name.startsWith(prefix)) {
                    continue;
                }
                long number = name.equals(baseName) ? 0 : parseNumber(name, prefix);
                BasicFileAttributes attributes = readAttributes(entry);
                if (!attributes.isRegularFile() || attributes.isSymbolicLink()) {
                    // 관리 이름의 link·directory를 다른 파일로 따라가거나 무시하면 안 됨
                    throw new IllegalStateException("Non-regular WAL segment. segment=" + number);
                }
                files.add(new SegmentFile(number, entry, attributes.size()));
            }
            return null;
        });
        files.sort(Comparator.comparingLong(SegmentFile::number));
        for (int i = 0; i < files.size(); i++) {
            SegmentFile file = files.get(i);
            if (i > 0 && file.number() - files.get(i - 1).number() != 1) {
                // 양의 정렬 번호의 차이로 overflow 없이 중간 유실·별칭 중복 검출
                throw new IllegalStateException("Non-contiguous WAL segments. segment=" + file.number());
            }
            if (file.size() == 0 && (i < files.size() - 1 || files.size() == 1 && file.number() != 0)) {
                throw new IllegalStateException("Empty closed or isolated numbered WAL segment. segment=" + file.number());
            }
        }
        return List.copyOf(files);
    }

    private long parseNumber(String name, String prefix) {
        String suffix = name.substring(prefix.length());
        if (!suffix.matches("[0-9]{19}")) {
            throw new IllegalStateException("Non-canonical WAL segment name");
        }
        long number;
        try {
            number = Long.parseLong(suffix);
        } catch (NumberFormatException invalidNumber) {
            throw new IllegalStateException("WAL segment number exceeds range");
        }
        if (number <= 0 || !segmentPath(number).getFileName().toString().equals(name)) {
            throw new IllegalStateException("Non-canonical WAL segment number");
        }
        return number;
    }

    Path segmentPath(long number) {
        return number == 0 ? basePath : basePath.resolveSibling(
                basePath.getFileName() + ".seg-" + String.format(Locale.ROOT, "%019d", number));
    }

    private void requireUsable() {
        if (closed) throw new IllegalStateException("WAL storage is closed");
        if (poisoned) {
            throw new IllegalStateException("WAL storage is poisoned; restart recovery required");
        }
    }

    private RuntimeException fail(Throwable failure) {
        poisoned = true;
        recoveryScan = null;
        invalidatePositions();
        FileChannel owned = channel;
        channel = null;
        if (owned != null) {
            try {
                owned.close();
            } catch (IOException | RuntimeException | Error closeFailure) {
                failure = combine(failure, closeFailure);
            }
        }
        if (failure instanceof Error error) throw error;
        if (failure instanceof RuntimeException runtime) return runtime;
        return new IllegalStateException("WAL storage I/O failed", failure);
    }

    // try-with-resources의 suppressed 규칙과 달리 후속 close Error를 우선해야 하는 WAL 경계
    private static <T> T using(Closeable resource, IoSupplier<T> action) throws IOException {
        T result = null;
        Throwable failure = null;
        try {
            result = action.get();
        } catch (IOException | RuntimeException | Error problem) {
            failure = problem;
        }
        try {
            resource.close();
        } catch (IOException | RuntimeException | Error closeFailure) {
            failure = combine(failure, closeFailure);
        }
        if (failure instanceof Error error) throw error;
        if (failure instanceof RuntimeException runtime) throw runtime;
        if (failure instanceof IOException io) throw io;
        return result;
    }

    private static Throwable combine(Throwable first, Throwable next) {
        if (first == null) return next;
        if (first == next) return first;
        Throwable primary = first instanceof Error || !(next instanceof Error) ? first : next;
        Throwable secondary = primary == first ? next : first;
        for (Throwable suppressed : primary.getSuppressed()) {
            if (suppressed == secondary) return primary;
        }
        primary.addSuppressed(secondary);
        return primary;
    }

    @FunctionalInterface
    private interface IoSupplier<T> { T get() throws IOException; }

    // 실제 filesystem 연산 경계를 유지하는 package-private 실패 주입 seam
    DirectoryStream<Path> openDirectory(Path parent) throws IOException {
        return Files.newDirectoryStream(parent);
    }

    BasicFileAttributes readAttributes(Path path) throws IOException {
        return Files.readAttributes(path, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
    }

    FileChannel openFileChannel(Path path, StandardOpenOption... options) throws IOException {
        return FileChannel.open(path, options);
    }

    // empty/adoption force와 완성 record force를 구분하는 실패 주입 경계
    void forceFile(FileChannel writer, PixelMeasurement.Operation operation) throws IOException { writer.force(true); }

    BufferedReader openReader(Path path) throws IOException {
        return Files.newBufferedReader(path, StandardCharsets.UTF_8);
    }

    BufferedReader openReader(Path path, long offset) throws IOException {
        if (offset == 0) return openReader(path);
        FileChannel input = FileChannel.open(path, StandardOpenOption.READ);
        try {
            input.position(offset);
            return new BufferedReader(Channels.newReader(input, StandardCharsets.UTF_8.newDecoder(), -1));
        } catch (IOException | RuntimeException | Error failure) {
            return using(input, () -> { throw failure; });
        }
    }

    void createDirectories(Path directory) throws IOException {
        Files.createDirectories(directory);
    }

    void deleteFile(Path path) throws IOException {
        Files.delete(path);
    }

    record SegmentFile(long number, Path path, long size) { }
    private record Position(long seq, long segment, long offset, long line) { }
    private record ReadEnd(long seq, long line, long matchLine) { }
    private record FileStamp(Path path, String identity, long size, java.nio.file.attribute.FileTime modified) { }
    private record FileSet(List<SegmentFile> files, List<FileStamp> stamps) { }
    private record ScanResult(FileSet source, WalReplayBatch batch, long checkpoint,
                              Position match, Position tail, long lastComplete) { }
}
