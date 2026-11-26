package com.adri1711.randomevents.calendar;

import java.io.IOException;
import java.io.StringReader;
import java.io.StringWriter;
import java.nio.ByteBuffer;
import java.nio.channels.FileChannel;
import java.nio.charset.StandardCharsets;
import java.nio.file.AtomicMoveNotSupportedException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.time.DateTimeException;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Properties;
import java.util.Set;

/** Pure local persistence for the calendar cursor; callers perform I/O asynchronously. */
public final class CalendarStateStore {
    private static final String SCHEMA_VERSION = "1";
    private static final int MAX_FILE_BYTES = 16 * 1024;
    private static final Set<String> KEYS = Set.of("schema-version", "zone", "last-slot", "next-index");

    private CalendarStateStore() {
    }

    /** Loads committed state, returning {@code null} only when the file is absent. */
    public static CalendarPlan.State load(Path file) throws IOException {
        if (file == null) {
            throw new IOException("calendar state path is null");
        }
        Path path = file.toAbsolutePath().normalize();
        if (Files.notExists(path)) {
            return null;
        }
        if (Files.size(path) > MAX_FILE_BYTES) {
            throw new IOException("calendar state file exceeds 16 KiB");
        }

        byte[] bytes;
        try (var input = Files.newInputStream(path)) {
            bytes = input.readNBytes(MAX_FILE_BYTES + 1);
            if (bytes.length > MAX_FILE_BYTES || input.read() != -1) {
                throw new IOException("calendar state file exceeds 16 KiB");
            }
        }

        Properties properties = new Properties();
        try {
            properties.load(new StringReader(new String(bytes, StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException malformed) {
            throw new IOException("calendar state properties are malformed", malformed);
        }
        if (!KEYS.equals(properties.stringPropertyNames())) {
            throw new IOException("calendar state keys do not match schema version 1");
        }
        if (!SCHEMA_VERSION.equals(properties.getProperty("schema-version"))) {
            throw new IOException("unsupported calendar state schema version");
        }

        String zoneText = properties.getProperty("zone");
        String lastSlotText = properties.getProperty("last-slot");
        String nextIndexText = properties.getProperty("next-index");
        try {
            ZoneId.of(zoneText);
            LocalDateTime lastSlot = LocalDateTime.parse(lastSlotText, DateTimeFormatter.ISO_LOCAL_DATE_TIME);
            if (lastSlot.getSecond() != 0 || lastSlot.getNano() != 0) {
                throw new IOException("calendar state last-slot must have minute precision");
            }
            int nextIndex = Integer.parseInt(nextIndexText);
            if (nextIndex < 0) {
                throw new IOException("calendar state next-index must be nonnegative");
            }
            return new CalendarPlan.State(zoneText, lastSlot, nextIndex);
        } catch (DateTimeException | IllegalArgumentException invalid) {
            throw new IOException("calendar state values are invalid", invalid);
        }
    }

    /**
     * Writes one sibling temporary file, forces its contents, then replaces the
     * committed state. The caller is responsible for limiting this I/O to one
     * asynchronous operation at a time.
     */
    public static void save(Path file, CalendarPlan.State state) throws IOException {
        if (file == null || state == null) {
            throw new IOException("calendar state path and value are required");
        }
        Path target = file.toAbsolutePath().normalize();
        Path parent = target.getParent();
        if (parent == null || target.getFileName() == null) {
            throw new IOException("calendar state path must name a file");
        }
        Files.createDirectories(parent);

        Properties properties = new Properties();
        properties.setProperty("schema-version", SCHEMA_VERSION);
        properties.setProperty("zone", state.zoneId());
        properties.setProperty("last-slot", state.lastSlot().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME));
        properties.setProperty("next-index", Integer.toString(state.nextIndex()));
        StringWriter writer = new StringWriter();
        properties.store(writer, null);
        byte[] bytes = writer.toString().getBytes(StandardCharsets.UTF_8);

        Path temporary = Files.createTempFile(parent, "." + target.getFileName() + "-", ".tmp");
        boolean replaced = false;
        try {
            try (FileChannel channel = FileChannel.open(temporary,
                    StandardOpenOption.WRITE, StandardOpenOption.TRUNCATE_EXISTING)) {
                ByteBuffer buffer = ByteBuffer.wrap(bytes);
                while (buffer.hasRemaining()) {
                    channel.write(buffer);
                }
                channel.force(true);
            }
            try {
                Files.move(temporary, target, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (AtomicMoveNotSupportedException unsupported) {
                Files.move(temporary, target, StandardCopyOption.REPLACE_EXISTING);
            }
            replaced = true;
        } finally {
            if (!replaced) {
                Files.deleteIfExists(temporary);
            }
        }
    }
}