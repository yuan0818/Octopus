package io.yuan.octopus.service;

import io.yuan.octopus.analyzer.AnalysisDispatcher;
import io.yuan.octopus.analyzer.JvmProjectAnalyzer;
import io.yuan.octopus.analyzer.ProjectAnalyzer;
import io.yuan.octopus.domain.DiscoveredProject;
import io.yuan.octopus.dto.request.LocalAnalysisRequest;
import io.yuan.octopus.entity.AnalysisTask;
import io.yuan.octopus.entity.AnalysisTaskStep;
import io.yuan.octopus.repository.AnalyzedProjectRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

class LocalAnalysisLanguagesTest {
    @TempDir Path root;
    private AnalysisTaskService tasks;
    private AnalysisDispatcher dispatcher;
    private AnalysisOrchestrationService service;

    @BeforeEach
    void setUp() {
        tasks = mock(AnalysisTaskService.class);
        dispatcher = mock(AnalysisDispatcher.class);
        LocalGitDetector git = mock(LocalGitDetector.class);
        when(git.detect(any())).thenReturn(Optional.empty());
        AnalysisTask task = AnalysisTask.builder().id(1L).status("RUNNING").build();
        when(tasks.createLocalTask(isNull(), anyString(), anyString())).thenReturn(task);
        when(tasks.getTask(1L)).thenReturn(task);
        when(tasks.getSteps(1L)).thenReturn(List.of(
                AnalysisTaskStep.builder().id(11L).stepName("SCAN").status("PENDING").build(),
                AnalysisTaskStep.builder().id(12L).stepName("PARSE_DEEP").status("PENDING").build()));
        service = new AnalysisOrchestrationService(
                mock(RepoConfigService.class), mock(GitService.class), mock(ProjectScanService.class),
                mock(CodeParseService.class), mock(CallGraphBuildService.class), mock(GraphStoreService.class),
                mock(MetadataStoreService.class), tasks, mock(AnalyzedProjectRepository.class),
                mock(BackendProjectFlagService.class), mock(PSIExecutor.class), git, dispatcher,
                new LocalPathPolicy(root.toString()), new LocalAnalysisSnapshots(root.resolve("snapshots").toString()), 1);
    }

    private ProjectAnalyzer adapter(String language) {
        ProjectAnalyzer adapter = mock(ProjectAnalyzer.class);
        when(adapter.getLanguage()).thenReturn(language);
        Path module = root.resolve(language.toLowerCase());
        when(adapter.scanProjects(any())).thenReturn(List.of(
                new DiscoveredProject(language, module, null, List.of(module), null)));
        when(adapter.analyzeDeep(any(), anyList(), any())).thenReturn(List.of());
        return adapter;
    }

    private void analyze() {
        try {
            service.startLocalAnalysis(new LocalAnalysisRequest(root.toString(), "mixed"));
        } finally {
            service.shutdownExecutor(); // Wait for the actual asynchronous pipeline.
        }
    }

    @Test
    void mixedWorkspaceRunsBothLanguagesExactlyOnce() {
        ProjectAnalyzer go = adapter("GO"), jvm = adapter("JVM");
        when(dispatcher.detectAllAnalyzers(any())).thenReturn(List.of(go, jvm));
        analyze();
        verify(go).analyzeDeep(any(), anyList(), any());
        verify(jvm).analyzeDeep(any(), anyList(), any());
        verify(tasks).updateTaskStatus(1L, "COMPLETED", null);
    }

    @Test
    void degradedLanguageDoesNotSkipOtherLanguagesAndRetainsWarning() {
        ProjectAnalyzer go = adapter("GO"), jvm = adapter("JVM");
        when(go.analyzeDeep(any(), anyList(), any())).thenReturn(List.of("service"));
        when(dispatcher.detectAllAnalyzers(any())).thenReturn(List.of(go, jvm));
        analyze();
        verify(jvm).analyzeDeep(any(), anyList(), any());
        verify(tasks).updateStepStatus(eq(11L), eq("DEGRADED"), contains("GO: service"));
    }

    @Test
    void failedLanguageCannotReportTheWholeWorkspaceAsCompleted() {
        ProjectAnalyzer go = adapter("GO"), jvm = adapter("JVM");
        when(jvm.analyzeDeep(any(), anyList(), any())).thenThrow(new IllegalStateException("JVM failed"));
        when(dispatcher.detectAllAnalyzers(any())).thenReturn(List.of(go, jvm));
        analyze();
        verify(go).analyzeDeep(any(), anyList(), any()); // the other language is still analyzed and stored
        verify(tasks).updateTaskStatus(1L, "FAILED", "JVM failed");
        verify(tasks, never()).updateTaskStatus(1L, "COMPLETED", null);
    }

    @Test
    void twoLanguagesClaimingOneModulePathDoNotOverwriteEachOther() {
        ProjectAnalyzer go = adapter("GO"), jvm = adapter("JVM");
        when(jvm.scanProjects(any())).thenReturn(List.of(new DiscoveredProject("JVM", root.resolve("go"), null, List.of(), null)));
        when(dispatcher.detectAllAnalyzers(any())).thenReturn(List.of(jvm, go));
        analyze();
        verify(go).analyzeDeep(any(), anyList(), any());
        verify(jvm, never()).analyzeDeep(any(), anyList(), any());
        verify(tasks).updateStepStatus(eq(11L), eq("DEGRADED"), contains("JVM: skipped"));
    }

    @Test
    void unrecognizedDirectoryRetainsSingleJvmFallback() {
        JvmProjectAnalyzer jvm = mock(JvmProjectAnalyzer.class);
        when(dispatcher.detectAllAnalyzers(any())).thenReturn(List.of());
        when(dispatcher.getJvmAnalyzer()).thenReturn(jvm);
        when(jvm.scanSingleProject(any(), eq("mixed"))).thenReturn(
                new DiscoveredProject("mixed", root, null, List.of(root), null));
        analyze();
        verify(jvm).scanSingleProject(any(), eq("mixed"));
        verify(jvm).analyzeDeep(any(), anyList(), any());
        verify(tasks).updateTaskStatus(1L, "COMPLETED", null);
    }
}
