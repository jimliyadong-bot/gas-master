package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.util.*;

/** Secret-free operator receipts, owner-only directory, atomic replacement or failure. */
final class GasM3InstallFiles
{
    static Path newProtocolDirectory() throws Exception {
        Path directory=Files.createTempDirectory("gas-m3-protocol-");protect(directory);return directory;
    }
    static void protect(Path directory) throws Exception {
        var acl=Files.getFileAttributeView(directory,AclFileAttributeView.class);
        if(acl!=null)acl.setAcl(List.of(AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(Files.getOwner(directory)).setPermissions(EnumSet.allOf(AclEntryPermission.class)).setFlags(AclEntryFlag.FILE_INHERIT,AclEntryFlag.DIRECTORY_INHERIT).build()));
        else Files.setPosixFilePermissions(directory,PosixFilePermissions.fromString("rwx------"));
    }
    static void write(Path file,Object value) throws Exception {
        assertFalse(Files.isSymbolicLink(file));Path temporary=file.resolveSibling(file.getFileName()+".tmp");assertFalse(Files.isSymbolicLink(temporary));
        Files.writeString(temporary,GasM3BackupArchive.JSON.writerWithDefaultPrettyPrinter().writeValueAsString(value));
        Files.move(temporary,file,StandardCopyOption.REPLACE_EXISTING,StandardCopyOption.ATOMIC_MOVE);
    }
    static Path protocolDirectory(String filename) throws Exception {
        assertNotNull(filename);Path receipt=Path.of(filename).toAbsolutePath().normalize();assertEquals("receipt.json",receipt.getFileName().toString());
        Path directory=receipt.getParent();assertTrue(directory.getFileName().toString().matches("gas-m3-protocol-[0-9]+"));
        assertFalse(Files.isSymbolicLink(directory));assertFalse(Files.isSymbolicLink(receipt));
        assertEquals(Path.of(System.getProperty("java.io.tmpdir")).toRealPath(),directory.toRealPath().getParent());
        assertEquals(directory.toRealPath(),receipt.toRealPath().getParent());return directory;
    }
    static <T> T read(Path file,Class<T> type) throws Exception {
        try{return GasM3BackupArchive.JSON.readValue(Files.readString(file),type);}
        catch(Exception failure){throw new IllegalStateException("Operator receipt rejected; contents are not logged");}
    }
}
