package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.util.*;

/** Explicit external maintenance attestation; not inferred from an idle session list. */
final class GasM3InstallationGate {
    static final Path BASE=Path.of("D:/Project/backups/gas");
    static class Window {
        public String id,action,operator,target,mode;
        public long startedAtMillis,expiresAtMillis;
        public boolean administratorsExcludeDependencyDdl,privateResourcesIsolated;
        public Window() { }
    }
    static void validate(Window w,String action,long now,String previousWindow) {
        assertNotNull(w);assertTrue(Set.of("PREPARE","INSTALL","CLEANUP").contains(action));assertEquals(action,w.action);
        assertEquals("127.0.0.1:3306/ry",w.target);
        assertEquals("PROJECT_READ_LOCK_WITH_ADMIN_DDL_EXCLUSION",w.mode);
        assertTrue(w.id!=null && w.id.matches("[0-9a-f]{32}"));assertNotEquals(previousWindow,w.id,"do not reuse the PREPARE window for INSTALL");
        assertTrue(w.operator!=null && !w.operator.isBlank() && w.operator.length()<=80);
        assertTrue(w.administratorsExcludeDependencyDdl && w.privateResourcesIsolated,"external administrator cooperation is required, not inferred");
        assertTrue(w.startedAtMillis>0 && w.startedAtMillis<=now && w.expiresAtMillis>now);
        assertTrue(w.expiresAtMillis>w.startedAtMillis && w.expiresAtMillis-w.startedAtMillis<=600000,"window exceeds ten minutes");
    }
    static Window load(String action,String previous) throws Exception {
        String path=System.getProperty("gas.m3.install.window.file");assertNotNull(path,"explicit external window receipt required");
        Window w=GasM3InstallFiles.read(Path.of(path),Window.class);validate(w,action,System.currentTimeMillis(),previous);
        assertTrue(System.currentTimeMillis()-w.startedAtMillis<=60000,"start each action with a fresh window");return w;
    }
    static Path createDirectory(String owner) throws Exception {
        assertTrue(owner.matches("[0-9a-f]{32}"));Files.createDirectories(BASE);
        Path directory=BASE.resolve("m3-"+owner);Files.createDirectory(directory);GasM3InstallFiles.protect(directory);return directory;
    }
    static Path directory(String receiptFile) throws Exception {
        assertNotNull(receiptFile);Path receipt=Path.of(receiptFile).toAbsolutePath().normalize();assertEquals("receipt.json",receipt.getFileName().toString());
        Path directory=receipt.getParent();assertTrue(directory.getFileName().toString().matches("m3-[0-9a-f]{32}"));
        assertFalse(Files.isSymbolicLink(directory));assertFalse(Files.isSymbolicLink(receipt));
        assertEquals(BASE.toRealPath(),directory.toRealPath().getParent());assertEquals(directory.toRealPath(),receipt.toRealPath().getParent());return directory;
    }
    static String digest(Path file) throws Exception {
        assertFalse(Files.isSymbolicLink(file));return HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(file)));
    }
}
