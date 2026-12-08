package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.Test;
import com.ruoyi.gas.GasM4IsolationGate.*;
import com.ruoyi.gas.GasM4IsolationLifecycle.*;

/** Real local file IO on synthetic receipts only; never opens JDBC or loads credentials. */
class GasM4IsolationJournalTest {
    static class Fixture implements AutoCloseable {
        final GasM4IsolationGate gate=new GasM4IsolationGate("11111111111111111111111111111111");
        final Instant start=Instant.parse("2026-01-01T00:00:00Z");
        final Approval approval=new Approval(gate.fingerprint(),start,start.plusSeconds(3600));
        final GasM4IsolationJournal store=GasM4IsolationJournal.create(gate,approval);
        final Path file=store.directory().resolve("journal.json");
        Snapshot planned(){return new Snapshot(gate.owner(),gate.fingerprint(),start,approval.expiresAt(),Phase.PLANNED,Map.of(Lane.TEST,State.PLANNED,Lane.VERIFY,State.PLANNED),Map.of(Lane.TEST,State.PLANNED,Lane.VERIFY,State.PLANNED),null);}
        Snapshot stopped(){return new Snapshot(gate.owner(),gate.fingerprint(),start,approval.expiresAt(),Phase.STOPPED,Map.of(Lane.TEST,State.CREATE_STARTED,Lane.VERIFY,State.PLANNED),planned().accounts(),"M4_CREATE_STOPPED_RESOURCES_RETAINED");}
        Snapshot read(){return GasM4IsolationJournal.inspect(file,gate,approval);}
        public void close() throws Exception {
            store.close();
            // Only this fixture's newly created directory. walk does not follow symbolic links.
            try(var paths=Files.walk(store.directory())){for(Path p:paths.sorted(Comparator.reverseOrder()).toList())Files.delete(p);}
        }
    }
    @Test void privateAtomicSnapshotsRoundTripAndRetainOriginalApprovalWindow() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());assertEquals(f.planned(),f.read());
            f.store.persist(f.stopped());assertEquals(f.stopped(),f.read());
            assertEquals(f.start,f.read().startsAt());assertEquals(f.approval.expiresAt(),f.read().expiresAt());
            try(var paths=Files.list(f.store.directory())){assertEquals(Set.of("journal.json","writer.lock"),new HashSet<>(paths.map(p->p.getFileName().toString()).toList()));}
        }
    }
    @Test void actualWriterLockRejectsOverlappingWriter() throws Exception {
        try(var f=new Fixture();var channel=FileChannel.open(f.store.directory().resolve("writer.lock"),StandardOpenOption.WRITE)) {
            assertThrows(OverlappingFileLockException.class,channel::tryLock);
        }
    }
    @Test void modifiedReceiptIsNeverOverwrittenAndPoisonsWriter() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());Files.writeString(f.file,"corrupt fixture");
            assertThrows(IllegalStateException.class,()->f.store.persist(f.stopped()));
            assertEquals("corrupt fixture",Files.readString(f.file));
            assertThrows(IllegalStateException.class,()->f.store.persist(f.planned()));
            assertEquals("corrupt fixture",Files.readString(f.file));assertThrows(IllegalStateException.class,f::read);
        }
    }
    @Test void preexistingNameBeforeFirstWriteIsNotOverwritten() throws Exception {
        try(var f=new Fixture()) {
            Files.writeString(f.file,"existing fixture");
            assertThrows(IllegalStateException.class,()->f.store.persist(f.planned()));assertEquals("existing fixture",Files.readString(f.file));
        }
    }
    @Test void duplicateUnknownTrailingAndChangedChecksumContentAreRejected() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());String original=Files.readString(f.file);
            for(String corrupted:List.of(original+" {}",original.replace("\"version\":1","\"version\":1,\"version\":1"),
                    original.replace("\"version\":1","\"version\":1,\"unexpected\":true"),original.replace("\"sequence\":1","\"sequence\":2"))) {
                assertFalse(original.equals(corrupted),"Malformed fixture must differ");Files.writeString(f.file,corrupted);assertThrows(IllegalStateException.class,f::read);
            }
        }
    }
    @Test void malformedScalarTypesAndMissingRecordFieldsAreNotCoercedIntoValidReceipts() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());String original=Files.readString(f.file);
            for(String corrupted:List.of(original.replace("\"version\":1","\"version\":1.9"),
                    original.replace("\"version\":1","\"version\":\"1\""),
                    original.replace("\"phase\":\"PLANNED\"","\"phase\":0"),
                    original.replace("\"owner\":\""+f.gate.owner()+"\"","\"owner\":"+f.gate.owner()),
                    original.replace("\"startsAt\":\""+f.start+"\"","\"startsAt\":"+f.start.getEpochSecond()),
                    original.replace(",\"error\":null",""))) {
                assertFalse(original.equals(corrupted),"Malformed fixture must differ");Files.writeString(f.file,corrupted);assertThrows(IllegalStateException.class,f::read);
            }
        }
    }
    @Test void otherOwnerPlanOrChangedWindowCannotReadReceipt() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());var other=new GasM4IsolationGate("22222222222222222222222222222222");
            assertThrows(IllegalStateException.class,()->GasM4IsolationJournal.inspect(f.file,other,new Approval(other.fingerprint(),f.start,f.approval.expiresAt())));
            assertThrows(IllegalStateException.class,()->GasM4IsolationJournal.inspect(f.file,f.gate,new Approval(f.gate.fingerprint(),f.start.plusSeconds(1),f.approval.expiresAt())));
        }
    }
    @Test void invalidPhaseProjectionAndUnboundedErrorTextCannotBeWritten() throws Exception {
        try(var f=new Fixture()) {
            Snapshot p=f.planned();Snapshot bad=new Snapshot(p.owner(),p.planSha256(),p.startsAt(),p.expiresAt(),Phase.READY,p.schemas(),p.accounts(),null);
            assertThrows(IllegalStateException.class,()->f.store.persist(bad));assertFalse(Files.exists(f.file));
        }
        try(var f=new Fixture()) {
            Snapshot p=f.planned();Snapshot bad=new Snapshot(p.owner(),p.planSha256(),p.startsAt(),p.expiresAt(),Phase.STOPPED,p.schemas(),p.accounts(),"raw adapter details");
            assertThrows(IllegalStateException.class,()->f.store.persist(bad));assertFalse(Files.exists(f.file));
        }
    }
    @Test void emptyOversizedAndWrongFilenameAreRejectedWithoutPayloadExposure() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());
            for(String value:List.of("","x".repeat(65537))) {
                Files.writeString(f.file,value);var error=assertThrows(IllegalStateException.class,f::read);
                assertEquals("M4_PRIVATE_JOURNAL_REJECTED",error.getMessage());assertNull(error.getCause());
            }
            assertThrows(IllegalStateException.class,()->GasM4IsolationJournal.inspect(f.store.directory().resolve("writer.lock"),f.gate,f.approval));
        }
    }
    @Test void permissionDriftIsRejectedWithoutRepairOrOverwrite() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());String original=Files.readString(f.file);
            var view=Files.getFileAttributeView(f.file,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
            if(view!=null) {
                var previous=view.getAcl();
                try {
                    // Windows coalesces duplicate ALLOW entries; use an actual, restrictive ACL change.
                    var deny=AclEntry.newBuilder().setType(AclEntryType.DENY).setPrincipal(previous.get(0).principal()).setPermissions(AclEntryPermission.EXECUTE).build();
                    view.setAcl(List.of(deny,previous.get(0)));
                    assertFalse(previous.equals(view.getAcl()),"ACL fixture must actually differ");
                    assertThrows(IllegalStateException.class,f::read);
                    assertThrows(IllegalStateException.class,()->f.store.persist(f.stopped()));
                } finally {view.setAcl(previous);}
            } else {
                var previous=Files.getPosixFilePermissions(f.file);
                try {
                    Files.setPosixFilePermissions(f.file,PosixFilePermissions.fromString("rw-r-----"));
                    assertThrows(IllegalStateException.class,f::read);
                    assertThrows(IllegalStateException.class,()->f.store.persist(f.stopped()));
                } finally {Files.setPosixFilePermissions(f.file,previous);}
            }
            assertTrue(original.equals(Files.readString(f.file)),"Receipt content must be preserved");
        }
    }
    @Test void deletedReceiptCannotBeSilentlyRecreatedByExistingWriter() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());Files.delete(f.file);
            assertThrows(IllegalStateException.class,()->f.store.persist(f.stopped()));assertFalse(Files.exists(f.file));
        }
    }
    @Test void incompleteLaneProjectionIsRejected() throws Exception {
        try(var f=new Fixture()) {
            Snapshot p=f.planned();Snapshot incomplete=new Snapshot(p.owner(),p.planSha256(),p.startsAt(),p.expiresAt(),p.phase(),Map.of(Lane.TEST,State.PLANNED),p.accounts(),null);
            assertThrows(IllegalStateException.class,()->f.store.persist(incomplete));assertFalse(Files.exists(f.file));
        }
    }
    @Test void closedWriterCannotSaveButColdInspectionDoesNotGrantExecution() throws Exception {
        try(var f=new Fixture()) {
            f.store.persist(f.planned());f.store.close();assertEquals(f.planned(),f.read());
            assertThrows(IllegalStateException.class,()->f.store.persist(f.stopped()));
            assertThrows(IllegalStateException.class,()->f.gate.requireApproval(f.approval,f.approval.expiresAt()));
        }
    }
}
