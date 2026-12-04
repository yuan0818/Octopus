package io.yuan.octopus.reconstruct.service;

import io.yuan.octopus.infra.common.SourceExploration.*;
import org.eclipse.jgit.api.Git;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.nio.file.*;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SourceExplorationServiceTest {
    @TempDir Path directory;
    void write(String path,String text)throws Exception {var file=directory.resolve(path);Files.createDirectories(file.getParent());Files.writeString(file,text);}
    String commit(Git git)throws Exception {git.add().addFilepattern(".").call();return git.commit().setMessage("fixture").setAuthor("Test","test@example.invalid").call().name();}
    SourceExplorationService service(Git git) {var provider=mock(GitSourceProvider.class);when(provider.getRepository(1)).thenReturn(git.getRepository());return new SourceExplorationService(provider);}
    Target target(String version,Options options){return new Target(1,version,options);}
    Options options(String path,String query,String cursor,int limit){return new Options(path,1,0,limit,query,false,true,null,cursor,1,200);}
    @Test void discoversOtherModulesAndReadsOriginalLinesBeyondPreviewAtPinnedCommit()throws Exception {
        try(var git=Git.init().setDirectory(directory.toFile()).call()) {
            write("api/Entry.java","class Entry {}\n");write("gateway/build.gradle.kts","plugins { java }\n");
            write("gateway/src/Policy.kt","// padding\n".repeat(4500)+"class Policy : GlobalFilter\n// exact line\n");
            write("gateway/src/main/resources/META-INF/services/example.Filter","example.Policy\n");String version=commit(git);
            write("gateway/src/Policy.kt","changed working tree");write("Untracked.java","untracked");
            var service=service(git);var first=service.tree(target(version,options("",null,null,1)));
            assertEquals(2,first.total());assertTrue(first.truncated());assertEquals(1,first.nextOffset());assertEquals("api",first.entries().getFirst().path());
            var page=service.tree(target(version,new Options("",1,1,1,null,null,null,null,null,null,null)));
            assertEquals("gateway",page.entries().getFirst().path());assertNull(page.nextOffset());
            var file=service.read(target(version,new Options("gateway/src/Policy.kt",null,null,null,null,null,null,null,null,4501,4502)));
            assertEquals("OK",file.status());assertEquals("class Policy : GlobalFilter\n// exact line",file.text());assertEquals(4502,file.totalLines());assertFalse(file.truncated());
            var build=service.read(target(version,options("gateway/build.gradle.kts",null,null,20)));assertTrue(build.text().contains("plugins"));
            assertThrows(IllegalArgumentException.class,()->service.read(target(version,options("Untracked.java",null,null,20))));
            assertThrows(IllegalArgumentException.class,()->service.tree(target("HEAD",Options.root())));
        }
    }
    @Test void searchesTextNotNamesWithRegexGlobAndLosslessContinuation()throws Exception {
        try(var git=Git.init().setDirectory(directory.toFile()).call()) {
            write("gateway/A.java","class Policy {\nString type = \"GlobalFilter\";\n// GlobalFilter again\n}\n");
            write("api/B.java","// GatewayFilter\n");write("gateway/app.yml","filters: GlobalFilter\n");String version=commit(git);var service=service(git);
            var o=new Options("",null,null,1,"GlobalFilter|GatewayFilter",true,true,"**/*.java",null,null,null);
            var result=service.search(target(version,o));var found=new ArrayList<String>();int attempts=0;
            while(true) {
                found.addAll(result.matches().stream().map(m->m.path()+":"+m.line()).toList());
                if(result.complete())break;assertTrue(++attempts<5);
                result=service.search(target(version,new Options("",null,null,1,o.query(),true,true,o.glob(),result.nextCursor(),null,null)));
            }
            assertEquals(List.of("api/B.java:1","gateway/A.java:2","gateway/A.java:3"),found);
            var literal=service.search(target(version,options("gateway","GlobalFilter|GatewayFilter",null,40)));assertTrue(literal.matches().isEmpty());assertTrue(literal.complete());
            var first=service.search(target(version,o));
            assertThrows(IllegalArgumentException.class,()->service.search(target(version,options("","changed",first.nextCursor(),10))));
            assertThrows(IllegalArgumentException.class,()->service.search(target(version,new Options("",null,null,40,"[",true,true,null,null,null,null))));
        }
    }
    @Test void noMatchPageIsNotClaimedAsCompleteAndSkippedContentIsExplicit()throws Exception {
        try(var git=Git.init().setDirectory(directory.toFile()).call()) {
            for(int i=0;i<402;i++)write(String.format("many/%04d.txt",i),i==401?"needle":"nothing");
            Files.write(directory.resolve("binary.dat"),new byte[]{0,1,2});Files.createSymbolicLink(directory.resolve("outside"),Path.of("/etc/passwd"));
            String version=commit(git);var service=service(git);var first=service.search(target(version,options("","needle",null,40)));
            assertFalse(first.complete());assertTrue(first.matches().isEmpty());assertTrue(first.skipped().stream().anyMatch(s->s.reason().equals("BINARY")));
            var second=service.search(target(version,options("","needle",first.nextCursor(),40)));assertEquals("many/0401.txt",second.matches().getFirst().path());assertTrue(second.complete());
            assertTrue(second.skipped().stream().anyMatch(s->s.reason().equals("SYMLINK")));
            assertEquals("SYMLINK",service.read(target(version,options("outside",null,null,20))).status());
            assertEquals("BINARY",service.read(target(version,options("binary.dat",null,null,20))).status());
            assertThrows(IllegalArgumentException.class,()->service.read(target(version,options("../outside",null,null,20))));
            assertThrows(IllegalArgumentException.class,()->service.search(target(version,options("absent","needle",null,20))));
        }
    }
    @Test void lineBudgetReportsExactContinuationAndOversizedLines()throws Exception {
        try(var git=Git.init().setDirectory(directory.toFile()).call()) {
            write("long.txt",("a".repeat(500)+"\r\n").repeat(200));write("one.txt","x".repeat(25000)+"\nend\n");String version=commit(git);var service=service(git);
            var first=service.read(target(version,options("long.txt",null,null,20)));assertTrue(first.truncated());assertEquals(first.endLine()+1,first.nextLine());assertFalse(first.text().contains("\r"));
            var next=service.read(target(version,new Options("long.txt",null,null,null,null,null,null,null,null,first.nextLine(),first.nextLine()+2)));assertEquals(3,next.text().lines().count());
            var oversized=service.read(target(version,options("one.txt",null,null,20)));assertFalse(oversized.warnings().isEmpty());assertEquals(2,oversized.nextLine());
        }
    }
}
