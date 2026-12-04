package io.yuan.octopus.service;

import io.yuan.octopus.analyzer.AnalysisContext;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import static org.junit.jupiter.api.Assertions.*;

class LocalAnalysisSnapshotsTest {
    @TempDir Path temporary;
    @Test void analyzesCommitObjectsDespiteModifiedDeletedAndUntrackedWorkspaceFiles() throws Exception {
        Path root=Files.createDirectories(temporary.resolve("repo"));
        try(var git=Git.init().setDirectory(root.toFile()).call()) {
            Files.writeString(root.resolve("Api.java"),"class Api { int value=1; }");
            Files.writeString(root.resolve("Deleted.java"),"class Deleted {}");
            git.add().addFilepattern(".").call();
            String commit=git.commit().setMessage("baseline").setAuthor("fixture","fixture@example.invalid").call().name();
            Files.writeString(root.resolve("Api.java"),"class Api { int value=2; }");
            Files.delete(root.resolve("Deleted.java"));Files.writeString(root.resolve("Uncommitted.java"),"class Uncommitted {}");
            var snapshots=new LocalAnalysisSnapshots(temporary.resolve("snapshots").toString());Path pinned;
            try(var snapshot=snapshots.open(root,commit)) {
                pinned=snapshot.path();assertNotEquals(root,pinned);
                assertEquals(root.getFileName(),pinned.getFileName(),"root module name remains stable");
                assertTrue(Files.readString(pinned.resolve("Api.java")).contains("value=1"));
                assertTrue(Files.exists(pinned.resolve("Deleted.java")));assertFalse(Files.exists(pinned.resolve("Uncommitted.java")));
                var context=new AnalysisContext(pinned,"main",commit,null,1L,snapshot.original());
                assertEquals(root.resolve("Api.java").toRealPath().toString(),context.sourcePath(pinned.resolve("Api.java").toString()));
                assertTrue(Files.readString(root.resolve("Api.java")).contains("value=2"));
            }
            assertFalse(Files.exists(pinned));assertTrue(Files.exists(root.resolve("Uncommitted.java")));
        }
    }
    @Test void moduleSnapshotsKeepTheOriginalIdentityAndDoNotFollowANewerHead() throws Exception {
        Path root=Files.createDirectories(temporary.resolve("repo")),module=Files.createDirectories(root.resolve("module"));
        try(var git=Git.init().setDirectory(root.toFile()).call()) {
            Files.writeString(module.resolve("Api.java"),"old");git.add().addFilepattern(".").call();
            String old=git.commit().setMessage("old").setAuthor("fixture","fixture@example.invalid").call().name();
            Files.writeString(module.resolve("Api.java"),"new");git.add().addFilepattern(".").call();
            git.commit().setMessage("new").setAuthor("fixture","fixture@example.invalid").call();
            try(var snapshot=new LocalAnalysisSnapshots(temporary.resolve("snapshots").toString()).open(module,old)) {
                assertEquals("old",Files.readString(snapshot.path().resolve("Api.java")));
                assertEquals(module.toRealPath(),snapshot.original());
            }
        }
    }
    @Test void aCommitCannotEscapeTheSnapshotThroughASymlink() throws Exception {
        Path root=Files.createDirectories(temporary.resolve("repo"));
        try(var git=Git.init().setDirectory(root.toFile()).call()) {
            Files.createSymbolicLink(root.resolve("external"),Path.of("../../outside"));git.add().addFilepattern(".").call();
            String commit=git.commit().setMessage("link").setAuthor("fixture","fixture@example.invalid").call().name();
            var snapshots=new LocalAnalysisSnapshots(temporary.resolve("snapshots").toString());
            assertThrows(java.io.IOException.class,()->snapshots.open(root,commit));
            try(var files=Files.list(temporary.resolve("snapshots"))){assertEquals(0,files.count());}
        }
    }
}
