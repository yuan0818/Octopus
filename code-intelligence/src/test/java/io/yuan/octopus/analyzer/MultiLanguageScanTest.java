package io.yuan.octopus.analyzer;

import io.yuan.octopus.domain.DiscoveredProject;
import io.yuan.octopus.entity.RepoSnapshot;
import org.junit.jupiter.api.Test;

import java.nio.file.Path;
import java.util.*;

import static org.junit.jupiter.api.Assertions.*;

/** G3：混合语言仓库在本地、仓库与变更流水线中都分析全部语言，且不会互相覆盖同一项目记录。 */
class MultiLanguageScanTest {
    private static final Path ROOT = Path.of("/repo");
    private static final RepoSnapshot SNAPSHOT = new RepoSnapshot(ROOT, "local:///repo", null, null);

    private static DiscoveredProject project(String name, String path) {
        return new DiscoveredProject(name, ROOT.resolve(path), null, List.of(), null);
    }

    private static ProjectAnalyzer analyzer(String language, int priority, List<DiscoveredProject> projects, RuntimeException deepFailure) {
        return new ProjectAnalyzer() {
            @Override public String getLanguage() { return language; }
            @Override public boolean supports(Path projectRoot) { return true; }
            @Override public int getPriority() { return priority; }
            @Override public List<DiscoveredProject> scanProjects(RepoSnapshot snapshot) { return projects; }
            @Override public DiscoveredProject scanSingleProject(Path projectRoot, String projectName) { return project(projectName, ""); }
            @Override public List<String> analyzeDeep(AnalysisContext ctx, List<DiscoveredProject> found, RepoSnapshot snapshot) {
                if (deepFailure != null) throw deepFailure;
                return List.of();
            }
        };
    }

    @Test
    void ordersAnalyzersByPriorityThenLanguageIndependentOfRegistration() {
        var go = analyzer("GO", 10, List.of(), null);
        var jvm = analyzer("JVM", 10, List.of(), null);
        var dispatcher = new AnalysisDispatcher(List.of(go, jvm));
        assertEquals(List.of("GO", "JVM"), MultiLanguageScan.analyzers(dispatcher, ROOT).stream().map(ProjectAnalyzer::getLanguage).toList());
        var reversed = new AnalysisDispatcher(List.of(jvm, go));
        assertEquals(List.of("GO", "JVM"), MultiLanguageScan.analyzers(reversed, ROOT).stream().map(ProjectAnalyzer::getLanguage).toList());
    }

    @Test
    void aProjectRecordClaimedByOneLanguageIsNotOverwrittenByAnother() {
        var jvm = analyzer("JVM", 10, List.of(project("service", "service"), project("api", "api")), null);
        var go = analyzer("GO", 10, List.of(project("service", "service"), project("worker", "worker")), null);
        var byPath = MultiLanguageScan.scan(List.of(jvm, go), SNAPSHOT, ROOT, false, null, false);
        assertEquals(List.of("service", "api", "worker"), byPath.projects().stream().map(DiscoveredProject::projectName).toList());
        assertEquals(1, byPath.warnings().size());
        assertTrue(byPath.warnings().getFirst().startsWith("GO: skipped /repo/service"));

        // Configured repositories key project records by name, so different paths with one name also collide.
        var sameName = analyzer("GO", 10, List.of(project("api", "cmd/api")), null);
        var byName = MultiLanguageScan.scan(List.of(jvm, sameName), SNAPSHOT, ROOT, true, null, false);
        assertEquals(List.of("service", "api"), byName.projects().stream().map(DiscoveredProject::projectName).toList());
        assertTrue(byName.warnings().getFirst().startsWith("GO: skipped api"));
        assertTrue(byName.projects("GO").isEmpty());
        assertFalse(byName.hasNonJvmProjects());
    }

    @Test
    void aFailingLanguageDoesNotStopTheOthersButStillFailsTheRun() {
        var jvm = analyzer("JVM", 10, List.of(project("service", "service")), null);
        var go = analyzer("GO", 10, List.of(project("worker", "worker")), new IllegalStateException("go toolchain missing"));
        var scan = MultiLanguageScan.scan(List.of(go, jvm), SNAPSHOT, ROOT, false, null, false);
        assertTrue(scan.hasNonJvmProjects());
        var analyzed = new ArrayList<String>();
        var failure = assertThrows(IllegalStateException.class, () -> scan.analyze(part -> {
            analyzed.add(part.analyzer().getLanguage());
            return part.analyzer().analyzeDeep(null, part.projects(), SNAPSHOT);
        }, false));
        assertEquals("go toolchain missing", failure.getMessage());
        assertEquals(List.of("GO", "JVM"), analyzed);

        analyzed.clear();
        assertThrows(IllegalStateException.class, () -> scan.analyze(part -> {
            analyzed.add(part.analyzer().getLanguage());
            return part.analyzer().analyzeDeep(null, part.projects(), SNAPSHOT);
        }, true));
        assertEquals(List.of("GO"), analyzed);
    }

    @Test
    void singleProjectFallbackOnlyAppliesToSingleLanguageWorkspaces() {
        var emptyJvm = analyzer("JVM", 10, List.of(), null);
        assertEquals(List.of("demo"), MultiLanguageScan.scan(List.of(emptyJvm), SNAPSHOT, ROOT, false, "demo", false)
                .projects().stream().map(DiscoveredProject::projectName).toList());
        var go = analyzer("GO", 10, List.of(project("worker", "worker")), null);
        assertEquals(List.of("worker"), MultiLanguageScan.scan(List.of(emptyJvm, go), SNAPSHOT, ROOT, false, "demo", false)
                .projects().stream().map(DiscoveredProject::projectName).toList());
    }
}
