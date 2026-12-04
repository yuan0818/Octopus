package io.yuan.octopus.service;

import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.storage.file.FileRepositoryBuilder;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import java.io.IOException;
import java.nio.file.*;
import java.util.Comparator;

/** Analyzers see a private tree of the requested commit, never the mutable checkout. */
@Component
public class LocalAnalysisSnapshots {
    private final Path directory;
    public LocalAnalysisSnapshots(@Value("${octopus.analysis.snapshot-root:${octopus.git.local-repo-base:/data/repos}/.analysis-snapshots}") String directory) {
        this.directory=Path.of(directory);
    }
    public record Snapshot(Path path, Path original, Path temporaryRoot) implements AutoCloseable {
        @Override public void close() {
            if(temporaryRoot==null)return;
            try(var files=Files.walk(temporaryRoot)) {
                for(var file:files.sorted(Comparator.reverseOrder()).toList())Files.deleteIfExists(file);
            } catch(IOException e) {
                org.slf4j.LoggerFactory.getLogger(LocalAnalysisSnapshots.class).warn("Cannot remove analysis snapshot {}",temporaryRoot,e);
            }
        }
    }
    public Snapshot open(Path selected,String commit) throws IOException {
        Path original=selected.toRealPath();
        if(commit==null)return new Snapshot(original,original,null);
        if(!commit.matches("[a-fA-F0-9]{40}"))throw new IllegalArgumentException("分析快照需要完整提交编号");
        try(var repo=new FileRepositoryBuilder().findGitDir(original.toFile()).setMustExist(true).build();var walk=new RevWalk(repo)) {
            Path root=repo.getWorkTree().toPath().toRealPath();
            if(!original.startsWith(root))throw new IllegalArgumentException("分析目录不属于所选仓库");
            var revision=walk.parseCommit(ObjectId.fromString(commit));
            Files.createDirectories(directory);
            Path temporaryRoot=Files.createTempDirectory(directory,"analysis-").toAbsolutePath().normalize();
            // Keep the repository directory name: scanners may use it as the root module name.
            Path target=Files.createDirectory(temporaryRoot.resolve(root.getFileName()));
            var snapshot=new Snapshot(target.resolve(root.relativize(original)),original,temporaryRoot);
            try(var tree=new TreeWalk(repo)) {
                tree.addTree(revision.getTree());tree.setRecursive(true);
                long bytes=0;int count=0;
                while(tree.next()) {
                    if(Thread.currentThread().isInterrupted())throw new IOException("分析快照已取消");
                    if(++count>200000)throw new IOException("分析快照超过文件数量限制");
                    Path file=target.resolve(tree.getPathString()).normalize();
                    if(!file.startsWith(target))throw new IOException("提交包含非法文件路径");
                    var mode=tree.getFileMode(0);
                    if(mode.equals(FileMode.GITLINK))throw new IOException("分析快照包含子模块，需要先提供子模块的固定版本快照");
                    var blob=repo.open(tree.getObjectId(0),Constants.OBJ_BLOB);
                    bytes+=blob.getSize();if(bytes>1024L*1024*1024)throw new IOException("分析快照超过 1 GiB 限制");
                    Files.createDirectories(file.getParent());
                    if(mode.equals(FileMode.SYMLINK)) {
                        Path link=Path.of(new String(blob.getBytes(4096),java.nio.charset.StandardCharsets.UTF_8));
                        if(link.isAbsolute() || !file.getParent().resolve(link).normalize().startsWith(target))
                            throw new IOException("提交中的符号链接指向仓库之外");
                        Files.createSymbolicLink(file,link);
                    } else {
                        try(var output=Files.newOutputStream(file,StandardOpenOption.CREATE_NEW)){blob.copyTo(output);}
                        if(mode.equals(FileMode.EXECUTABLE_FILE))file.toFile().setExecutable(true,true);
                    }
                }
                if(!Files.isDirectory(snapshot.path()))throw new IOException("分析目录不存在于所选提交");
                return snapshot;
            } catch(Exception e) {snapshot.close();throw e;}
        }
    }
}
