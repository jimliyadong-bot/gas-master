package com.ruoyi.gas;

import static org.junit.jupiter.api.Assertions.*;
import java.nio.file.*;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import com.ruoyi.gas.GasM4IsolationGate.*;

/** Offline preparation only; connector spies must never be opened. */
class GasM4DatabasePreparationTest {
    @Test void pinnedSourcesYieldOnly54CreatesAndTwoM4Alters()throws Exception {
        var ddl=GasM4FixtureSchema.load(Path.of("..","sql"));assertEquals(56,ddl.size());
        assertEquals(54,ddl.stream().filter(GasM4FixtureSchema.Ddl::create).count());
        assertEquals(Set.of("gas_refund","gas_pay_txn"),new HashSet<>(ddl.stream().filter(d->!d.create()).map(GasM4FixtureSchema.Ddl::table).toList()));
        assertTrue(ddl.stream().anyMatch(d->d.table().equals("gas_redeem_verification")));
        assertTrue(ddl.stream().anyMatch(d->d.table().equals("gas_refund_event")));
        for(var d:ddl){assertTrue(d.sql().startsWith(d.create()?"create table ":"alter table "));assertFalse(d.sql().toLowerCase(Locale.ROOT).contains("if not exists"));}
    }
    @Test void everyDdlTargetsOnlyTheExactApprovedCatalog()throws Exception {
        var gate=new GasM4IsolationGate(GasM4OwnedJdbc.OWNER);
        for(Target t:gate.targets())for(var d:GasM4FixtureSchema.load(Path.of("..","sql"))) {
            String sql=GasM4FixtureSchema.qualify(d,gate,t);
            assertTrue(sql.startsWith((d.create()?"create table ":"alter table ")+"`"+t.catalog()+"`.`"+d.table()+"` "));
        }
        var d=new GasM4FixtureSchema.Ddl("test",true,"create table test (id int)");
        assertThrows(IllegalStateException.class,()->GasM4FixtureSchema.qualify(d,gate,new Target(Lane.TEST,"ry",gate.target(Lane.TEST).username())));
    }
    @Test void lexerPreservesQuotedSemicolonsAndRemovesOnlyComments() {
        assertEquals(List.of("create table t (v varchar(20) comment 'a;b')","insert into t values('it''s;safe')"),GasM4FixtureSchema.split("-- comment\ncreate table t (v varchar(20) comment 'a;b'); /* ignored */ insert into t values('it''s;safe');"));
        assertEquals(1,GasM4FixtureSchema.split("create table t(v varchar(5) comment 'a\\\';b');").size());
        assertThrows(IllegalStateException.class,()->GasM4FixtureSchema.split("/*! execute */"));
        assertThrows(IllegalStateException.class,()->GasM4FixtureSchema.split("create table t(comment 'unterminated)"));
        assertThrows(IllegalStateException.class,()->GasM4FixtureSchema.split("/* unterminated"));
    }
    @Test void sourceChangeFailsBeforeAnySchemaIsReturned()throws Exception {
        Path root=Files.createTempDirectory("m4-schema-unit-");
        try {
            Files.writeString(root.resolve("ry_20261117.sql"),"create table unexpected(id int);");
            assertThrows(IllegalStateException.class,()->GasM4FixtureSchema.load(root));
        } finally {Files.deleteIfExists(root.resolve("ry_20261117.sql"));Files.delete(root);}
    }
    @Test void preparationDoesNotOpenConnectionAndForeignOwnerIsRejected()throws Exception {
        var gate=new GasM4IsolationGate(GasM4OwnedJdbc.OWNER);Instant start=Instant.parse("2026-01-01T00:00:00Z");
        var ddl=GasM4FixtureSchema.load(Path.of("..","sql"));AtomicInteger opened=new AtomicInteger();
        try(var operations=new GasM4OwnedJdbc(gate,new Approval(gate.fingerprint(),start,start.plusSeconds(3600)),()->{opened.incrementAndGet();throw new AssertionError("must not connect");},ddl)) {
            assertEquals(0,opened.get());assertThrows(IllegalStateException.class,operations::permit);assertEquals(0,opened.get());
        }
        var foreign=new GasM4IsolationGate("11111111111111111111111111111111");
        assertThrows(IllegalStateException.class,()->new GasM4OwnedJdbc(foreign,new Approval(foreign.fingerprint(),start,start.plusSeconds(3600)),()->{throw new AssertionError();},ddl));
    }
    @Test void grantCanonicalizationRetainsExtraPrivilegeScopeAndGrantOptionForExactComparison() {
        assertEquals("DELETE,INSERT,SELECT,UPDATE ON db.t TO u@127.0.0.1",GasM4OwnedJdbc.canonicalGrant("GRANT SELECT, INSERT, UPDATE, DELETE ON `db`.`t` TO `u`@`127.0.0.1`"));
        assertNotEquals("SELECT ON db.t TO u@127.0.0.1",GasM4OwnedJdbc.canonicalGrant("GRANT SELECT ON `db`.* TO `u`@`127.0.0.1`"));
        assertTrue(GasM4OwnedJdbc.canonicalGrant("GRANT SELECT ON db.t TO u@127.0.0.1 WITH GRANT OPTION").endsWith("WITH GRANT OPTION"));
        assertThrows(IllegalStateException.class,()->GasM4OwnedJdbc.canonicalGrant("GRANT role TO u"));
    }
}
