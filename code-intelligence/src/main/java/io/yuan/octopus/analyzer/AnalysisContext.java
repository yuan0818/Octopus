package io.yuan.octopus.analyzer;

import java.nio.file.Path;

/**
 * Carries all the context an analyzer needs to perform its work.
 *
 * @param projectRoot     the root directory of the workspace / repo checkout
 * @param branch          the git branch (or "local" for local-only analysis)
 * @param commitId        the commit SHA, or {@code null} for non-git projects
 * @param repoConfigId    the repo config entity ID, or {@code null} for local analysis
 * @param taskId          the analysis task entity ID (for status updates)
 */
public record AnalysisContext(
    Path projectRoot,
    String branch,
    String commitId,
    Long repoConfigId,
    Long taskId,
    Path originalRoot
) {
    public AnalysisContext(Path projectRoot,String branch,String commitId,Long repoConfigId,Long taskId) {
        this(projectRoot,branch,commitId,repoConfigId,taskId,projectRoot);
    }
    public String sourcePath(String source) {
        if(source==null || source.isBlank() || projectRoot.equals(originalRoot))return source;
        Path path=Path.of(source).toAbsolutePath().normalize(),root=projectRoot.toAbsolutePath().normalize();
        return path.startsWith(root)?originalRoot.resolve(root.relativize(path)).normalize().toString():source;
    }
    public io.yuan.octopus.domain.ParseResult sourcePaths(io.yuan.octopus.domain.ParseResult parsed) {
        return new io.yuan.octopus.domain.ParseResult(parsed.parsedFiles().stream().map(f->new io.yuan.octopus.domain.ParsedFile(
                sourcePath(f.filePath()),f.packageName(),f.imports(),f.classes().stream().map(c->new io.yuan.octopus.domain.ParsedClass(
                c.qualifiedName(),c.simpleName(),c.classType(),c.modifiers(),c.parentClass(),c.interfaces(),c.methods(),c.fields(),c.annotations(),sourcePath(c.sourceFilePath()),c.externalDependencies())).toList())).toList(),
                parsed.errors().stream().map(e->new io.yuan.octopus.domain.ParseError(sourcePath(e.filePath()),e.errorMessage())).toList());
    }
    private io.yuan.octopus.domain.MethodNode sourcePath(io.yuan.octopus.domain.MethodNode n) {
        return new io.yuan.octopus.domain.MethodNode(n.qualifiedClassName(),n.methodName(),n.parameterTypes(),n.returnType(),n.modifiers(),n.signature(),sourcePath(n.sourceFilePath()),n.sourceCode());
    }
    public io.yuan.octopus.domain.CallGraph sourcePaths(io.yuan.octopus.domain.CallGraph graph) {
        return new io.yuan.octopus.domain.CallGraph(graph.nodes().stream().map(this::sourcePath).collect(java.util.stream.Collectors.toSet()),
                graph.edges().stream().map(e->new io.yuan.octopus.domain.CallEdge(sourcePath(e.caller()),sourcePath(e.callee()),e.callType(),e.lineNumber())).collect(java.util.stream.Collectors.toSet()));
    }
}
