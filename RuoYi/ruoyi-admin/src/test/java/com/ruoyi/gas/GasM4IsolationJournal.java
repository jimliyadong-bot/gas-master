package com.ruoyi.gas;

import java.nio.ByteBuffer;
import java.nio.channels.*;
import java.nio.file.*;
import java.nio.file.attribute.*;
import java.security.MessageDigest;
import java.util.*;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.databind.*;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.ruoyi.gas.GasM4IsolationGate.*;
import com.ruoyi.gas.GasM4IsolationLifecycle.*;

/** Private single-writer snapshot storage. No credentials or JDBC. Cold reads are inspection ONLY,
 * not restart authorization, live ownership proof, or protection against rollback by the OS owner.
 * Atomic rename is required; no non-atomic fallback. Surviving temp files are retained on failure.
 */
final class GasM4IsolationJournal implements Store,AutoCloseable {
    private static final ObjectMapper JSON=new ObjectMapper().registerModule(new JavaTimeModule())
        .disable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS).enable(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS)
        .enable(JsonParser.Feature.STRICT_DUPLICATE_DETECTION).enable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).enable(DeserializationFeature.FAIL_ON_NULL_FOR_PRIMITIVES)
        .enable(DeserializationFeature.FAIL_ON_MISSING_CREATOR_PROPERTIES).enable(DeserializationFeature.FAIL_ON_NUMBERS_FOR_ENUMS)
        .disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT);
    private static final int MAX_BYTES=65536;
    record Body(int version,long sequence,Snapshot snapshot) { }
    record Envelope(Body body,String sha256) { }
    private final GasM4IsolationGate gate;
    private final Approval approval;
    private final Path directory,file;
    private final FileChannel lockChannel;
    private final FileLock lock;
    private byte[] expectedBytes;
    private long sequence;
    private boolean closed;

    private GasM4IsolationJournal(GasM4IsolationGate gate,Approval approval,Path directory,FileChannel channel,FileLock lock) {
        this.gate=gate;this.approval=approval;this.directory=directory;this.file=directory.resolve("journal.json");
        this.lockChannel=channel;this.lock=lock;
    }
    static GasM4IsolationJournal create(GasM4IsolationGate gate,Approval approval) {
        FileChannel channel=null;FileLock lock=null;
        try {
            gate.requireApproval(approval,approval.startsAt()); // Content consistency only; no live execution permit.
            Path base=Path.of(System.getProperty("java.io.tmpdir")).toRealPath();
            Path directory=Files.createTempDirectory(base,"gas-m4-journal-",privateAttribute(base,true));
            protect(directory,true);checkDirectory(directory);
            Path lockFile=Files.createFile(directory.resolve("writer.lock"),privateAttribute(directory,false));
            protect(lockFile,false);checkPrivate(lockFile,false);
            channel=FileChannel.open(lockFile,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS);lock=channel.tryLock();
            need(lock!=null);
            return new GasM4IsolationJournal(gate,approval,directory,channel,lock);
        } catch(Exception failure) {
            try {if(lock!=null)lock.release();} catch(Exception ignored) { }
            try {if(channel!=null)channel.close();} catch(Exception ignored) { }
            throw rejected(); // Do not delete partially created evidence directories.
        }
    }
    Path directory() {return directory;}
    private static UserPrincipal currentOwner() throws Exception {
        return FileSystems.getDefault().getUserPrincipalLookupService().lookupPrincipalByName(System.getProperty("user.name"));
    }
    private static List<AclEntry> acl(boolean directory) throws Exception {
        var builder=AclEntry.newBuilder().setType(AclEntryType.ALLOW).setPrincipal(currentOwner()).setPermissions(EnumSet.allOf(AclEntryPermission.class));
        if(directory)builder.setFlags(AclEntryFlag.FILE_INHERIT,AclEntryFlag.DIRECTORY_INHERIT);
        return List.of(builder.build());
    }
    private static FileAttribute<?> privateAttribute(Path parent,boolean directory) throws Exception {
        if(Files.getFileAttributeView(parent,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS)!=null) {
            List<AclEntry> entries=acl(directory);
            return new FileAttribute<List<AclEntry>>() {public String name(){return "acl:acl";} public List<AclEntry> value(){return entries;}};
        }
        return PosixFilePermissions.asFileAttribute(PosixFilePermissions.fromString(directory?"rwx------":"rw-------"));
    }
    private static void protect(Path path,boolean directory) throws Exception {
        var view=Files.getFileAttributeView(path,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(view!=null)view.setAcl(acl(directory));
        else Files.setPosixFilePermissions(path,PosixFilePermissions.fromString(directory?"rwx------":"rw-------"));
    }
    private static void checkPrivate(Path path,boolean directory) throws Exception {
        var attributes=Files.readAttributes(path,BasicFileAttributes.class,LinkOption.NOFOLLOW_LINKS);
        need(!attributes.isSymbolicLink() && (directory?attributes.isDirectory():attributes.isRegularFile()));
        need(Files.getOwner(path,LinkOption.NOFOLLOW_LINKS).equals(currentOwner()));
        var view=Files.getFileAttributeView(path,AclFileAttributeView.class,LinkOption.NOFOLLOW_LINKS);
        if(view!=null)need(view.getAcl().equals(acl(directory)));
        else {
            need(Files.getPosixFilePermissions(path,LinkOption.NOFOLLOW_LINKS).equals(PosixFilePermissions.fromString(directory?"rwx------":"rw-------")));
            if(!directory && path.getFileSystem().supportedFileAttributeViews().contains("unix"))
                need(((Number)Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS)).longValue()==1);
        }
    }
    private static void checkDirectory(Path path) throws Exception {
        need(path.equals(path.toAbsolutePath().normalize()));
        need(path.getFileName().toString().matches("gas-m4-journal-[0-9]+"));
        need(path.getParent().equals(Path.of(System.getProperty("java.io.tmpdir")).toRealPath()));
        checkPrivate(path,true);need(path.toRealPath().equals(path));
    }
    private static byte[] readBytes(Path path) throws Exception {
        checkPrivate(path,false);
        try(var channel=FileChannel.open(path,StandardOpenOption.READ,LinkOption.NOFOLLOW_LINKS)) {
            need(channel.size()>0 && channel.size()<=MAX_BYTES);
            ByteBuffer buffer=ByteBuffer.allocate(MAX_BYTES+1);
            while(channel.read(buffer)>0) {need(buffer.position()<=MAX_BYTES);}
            need(buffer.position()>0 && buffer.position()<=MAX_BYTES);
            return Arrays.copyOf(buffer.array(),buffer.position());
        }
    }
    private static String digest(byte[] bytes) throws Exception {return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));}
    private static void validate(Snapshot snapshot,GasM4IsolationGate gate,Approval approval) {
        need(snapshot!=null && gate.owner().equals(snapshot.owner()) && gate.fingerprint().equals(snapshot.planSha256()));
        need(approval.startsAt().equals(snapshot.startsAt()) && approval.expiresAt().equals(snapshot.expiresAt()));
        need(snapshot.phase()!=null && snapshot.schemas().keySet().equals(EnumSet.allOf(Lane.class)) && snapshot.accounts().keySet().equals(EnumSet.allOf(Lane.class)));
        need(snapshot.error()==null || Set.of("M4_CREATE_STOPPED_RESOURCES_RETAINED","M4_CLEANUP_STOPPED_RESOURCES_RETAINED").contains(snapshot.error()));
        if(snapshot.phase()==Phase.PLANNED)need(snapshot.schemas().values().stream().allMatch(s->s==State.PLANNED) && snapshot.accounts().values().stream().allMatch(s->s==State.PLANNED));
        if(snapshot.phase()==Phase.READY)need(snapshot.schemas().values().stream().allMatch(s->s==State.READY) && snapshot.accounts().values().stream().allMatch(s->s==State.READY));
        if(snapshot.phase()==Phase.CLEANED)need(snapshot.schemas().values().stream().allMatch(s->s==State.PLANNED || s==State.DROPPED) && snapshot.accounts().values().stream().allMatch(s->s==State.PLANNED || s==State.DROPPED));
        if(snapshot.phase()==Phase.STOPPED)need(snapshot.error()!=null);
    }
    private void checkExpectedFile() throws Exception {
        if(expectedBytes==null)need(!Files.exists(file,LinkOption.NOFOLLOW_LINKS));
        else need(Arrays.equals(expectedBytes,readBytes(file)));
    }
    @Override public synchronized void persist(Snapshot snapshot) {
        try {
            need(!closed && lock.isValid());checkDirectory(directory);checkPrivate(directory.resolve("writer.lock"),false);
            validate(snapshot,gate,approval);checkExpectedFile();need(sequence<Long.MAX_VALUE);
            Body body=new Body(1,sequence+1,snapshot);
            byte[] bytes=JSON.writeValueAsBytes(new Envelope(body,digest(JSON.writeValueAsBytes(body))));need(bytes.length<=MAX_BYTES);
            Path temporary=Files.createTempFile(directory,".journal-",".tmp",privateAttribute(directory,false));
            protect(temporary,false);checkPrivate(temporary,false);
            try(var channel=FileChannel.open(temporary,StandardOpenOption.WRITE,LinkOption.NOFOLLOW_LINKS)) {
                ByteBuffer buffer=ByteBuffer.wrap(bytes);while(buffer.hasRemaining())channel.write(buffer);channel.force(true);
            }
            checkDirectory(directory);checkExpectedFile();
            Files.move(temporary,file,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            need(Arrays.equals(bytes,readBytes(file)));expectedBytes=bytes;sequence++;
        } catch(Exception failure) {closed=true;throw rejected();} // Permanently poison this writer after any uncertain write.
    }
    private static void validateJsonTypes(JsonNode root) {
        need(root!=null && root.isObject());text(root,"sha256");
        JsonNode body=root.get("body");need(body!=null && body.isObject());
        JsonNode version=body.get("version"),sequence=body.get("sequence");
        need(version!=null && version.isIntegralNumber() && version.canConvertToInt());
        need(sequence!=null && sequence.isIntegralNumber() && sequence.canConvertToLong());
        JsonNode snapshot=body.get("snapshot");need(snapshot!=null && snapshot.isObject());
        for(String key:List.of("owner","planSha256","startsAt","expiresAt","phase"))text(snapshot,key);
        JsonNode error=snapshot.get("error");need(error!=null && (error.isNull() || error.isTextual()));
        for(String key:List.of("schemas","accounts")) {
            JsonNode states=snapshot.get(key);need(states!=null && states.isObject());
            states.elements().forEachRemaining(value->need(value.isTextual()));
        }
    }
    private static void text(JsonNode object,String key) {need(object.has(key) && object.get(key).isTextual());}
    static Snapshot inspect(Path file,GasM4IsolationGate gate,Approval approval) {
        try {
            gate.requireApproval(approval,approval.startsAt());
            need(file.getFileName().toString().equals("journal.json"));checkDirectory(file.getParent());
            JsonNode tree=JSON.readTree(readBytes(file));validateJsonTypes(tree);
            Envelope envelope=JSON.treeToValue(tree,Envelope.class);
            need(envelope!=null && envelope.body()!=null && envelope.body().version()==1 && envelope.body().sequence()>0);
            need(digest(JSON.writeValueAsBytes(envelope.body())).equals(envelope.sha256()));
            validate(envelope.body().snapshot(),gate,approval);return envelope.body().snapshot();
        } catch(Exception failure) {throw rejected();}
    }
    @Override public synchronized void close() {
        closed=true;
        try {if(lock.isValid())lock.release();} catch(Exception ignored) { }
        try {lockChannel.close();} catch(Exception ignored) { }
    }
    private static void need(boolean condition) {if(!condition)throw rejected();}
    private static IllegalStateException rejected() {return new IllegalStateException("M4_PRIVATE_JOURNAL_REJECTED");}
}
