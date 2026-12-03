package io.yuan.octopus.analyzer;

import io.yuan.octopus.domain.DiscoveredProject;
import io.yuan.octopus.entity.RepoSnapshot;

import java.nio.file.Path;
import java.util.*;

/**
 * One workspace scanned by every analyzer that supports it. Shared by the local, repository and change pipelines so
 * a mixed-language workspace is analyzed the same way everywhere.
 * <p>
 * A project key (canonical path for local analysis, project name for a configured repository) already claimed by an
 * earlier analyzer stays with it. Both languages would share one project record and overwrite each other's graph and
 * HEAD metadata; the skipped module is reported as a warning instead of being lost silently.
 * <p>
 * A failing language never stops the others from being analyzed and stored, but the run still fails: a partial result
 * must not be reported as a completed analysis of the workspace.
 */
public final class MultiLanguageScan {
    public record Part(ProjectAnalyzer analyzer, List<DiscoveredProject> projects) {}

    @FunctionalInterface
    public interface Deep { List<String> run(Part part) throws Exception; }

    private final List<Part> parts;
    private final List<String> warnings;
    private final List<RuntimeException> scanFailures;

    private MultiLanguageScan(List<Part> parts, List<String> warnings, List<RuntimeException> scanFailures) {
        this.parts = List.copyOf(parts);
        this.warnings = List.copyOf(warnings);
        this.scanFailures = List.copyOf(scanFailures);
    }

    /** Supporting analyzers by priority (descending), then language, so the order never depends on bean registration. */
    public static List<ProjectAnalyzer> analyzers(AnalysisDispatcher dispatcher, Path root) {
        var found = new ArrayList<>(dispatcher.detectAllAnalyzers(root));
        if (found.isEmpty()) return List.of(dispatcher.getJvmAnalyzer());
        found.sort(Comparator.comparingInt(ProjectAnalyzer::getPriority).reversed().thenComparing(ProjectAnalyzer::getLanguage));
        return List.copyOf(found);
    }

    /**
     * @param keyByName    true for a configured repository (records keyed by project name), false for local paths
     * @param fallbackName single-project fallback name; applied only when exactly one analyzer is present
     * @param failFast     rethrow the first scan failure; otherwise scan the other languages and fail in {@link #analyze}
     */
    public static MultiLanguageScan scan(List<ProjectAnalyzer> analyzers, RepoSnapshot snapshot, Path root,
                                         boolean keyByName, String fallbackName, boolean failFast) {
        List<Part> parts = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        Map<String, String> owners = new HashMap<>();
        List<RuntimeException> failures = new ArrayList<>();
        for (ProjectAnalyzer analyzer : analyzers) {
            String language = analyzer.getLanguage();
            List<DiscoveredProject> found;
            try {
                found = analyzer.scanProjects(snapshot);
                if (found.isEmpty() && fallbackName != null && analyzers.size() == 1) {
                    found = List.of(analyzer.scanSingleProject(root, fallbackName));
                }
            } catch (RuntimeException e) {
                if (failFast) throw e;
                failures.add(e);
                continue;
            }
            List<DiscoveredProject> kept = new ArrayList<>();
            for (DiscoveredProject project : found) {
                String key = keyByName ? project.projectName() : project.projectPath().toAbsolutePath().normalize().toString();
                String owner = owners.putIfAbsent(key, language);
                if (owner == null) kept.add(project);
                else warnings.add(language + ": skipped " + key + " (same project record as " + owner + "; a project holds one language)");
            }
            parts.add(new Part(analyzer, kept));
        }
        return new MultiLanguageScan(parts, warnings, failures);
    }

    /**
     * Runs deep analysis per language and returns degraded modules prefixed with their language. With failFast the
     * first failure stops the run. Otherwise every language is analyzed and stored first, then the first failure
     * (scan or analysis) is rethrown with the others suppressed.
     */
    public List<String> analyze(Deep deep, boolean failFast) throws Exception {
        List<String> degraded = new ArrayList<>();
        List<Exception> failures = new ArrayList<>(scanFailures);
        if (failFast && !failures.isEmpty()) throw failures.getFirst();
        for (Part part : parts) {
            if (part.projects().isEmpty()) continue;
            String language = part.analyzer().getLanguage();
            try {
                for (String module : deep.run(part)) degraded.add(language + ": " + module);
            } catch (Exception e) {
                if (failFast) throw e;
                failures.add(e);
            }
        }
        if (!failures.isEmpty()) {
            Exception first = failures.getFirst();
            failures.stream().skip(1).forEach(first::addSuppressed);
            throw first;
        }
        return degraded;
    }

    public List<Part> parts() { return parts; }
    public List<String> warnings() { return warnings; }
    public List<DiscoveredProject> projects() { return parts.stream().flatMap(p -> p.projects().stream()).toList(); }
    public List<DiscoveredProject> projects(String language) {
        return parts.stream().filter(p -> p.analyzer().getLanguage().equals(language)).flatMap(p -> p.projects().stream()).toList();
    }
    /** True when a non-JVM language has modules; the repository diff only covers Java files and cannot skip them. */
    public boolean hasNonJvmProjects() {
        return parts.stream().anyMatch(p -> !"JVM".equals(p.analyzer().getLanguage()) && !p.projects().isEmpty());
    }

}
