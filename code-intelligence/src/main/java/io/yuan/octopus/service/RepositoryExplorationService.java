package io.yuan.octopus.service;

import org.springframework.stereotype.Service;
import com.github.javaparser.JavaParser;
import com.github.javaparser.ParserConfiguration;
import java.util.*;

/** Directory-first discovery and explicit file reads. No framework or class-name scoring. */
@Service
public class RepositoryExplorationService {
    public record Inventory(String repositoryKey, String name, String branch, String commitId, String environment,
                            List<RepositoryScopeService.Module> modules, List<String> files, List<String> warnings) {}
    public record ReadRequest(String repositoryKey, String branch, String commitId, String environment, List<String> files) {}
    public record MethodRequest(String repositoryKey, String branch, String commitId, List<String> targets) {}
    private final RepositoryScopeService scopes;
    private final GitMethodSourceClient source;
    public RepositoryExplorationService(RepositoryScopeService scopes, GitMethodSourceClient source) { this.scopes=scopes; this.source=source; }

    public Inventory inventory(String key, String branch, String commit, String environment) {
        if (commit==null || !commit.matches("[a-fA-F0-9]{40}")) throw new IllegalArgumentException("请选择仓库版本与环境");
        var scope=scopes.scopes().stream().filter(s->s.key().equals(key)).findFirst().orElseThrow(()->new IllegalArgumentException("仓库不存在"));
        var version=scopes.versions(key,branch,null).stream().filter(v->v.commitId().equals(commit)).findFirst().orElseThrow(()->new IllegalArgumentException("尚未分析此提交"));
        var ids=new HashSet<>(version.projectIds()); ids.addAll(version.missingProjectIds());
        var modules=new TreeMap<String,RepositoryScopeService.Module>();
        scope.modules().stream().filter(m->ids.contains(m.projectId())).forEach(m->modules.putIfAbsent(m.modulePath(),m));
        if (modules.isEmpty() || modules.size()>64) throw new IllegalArgumentException("仓库编排支持一至六十四个模块");
        var files=source.tree(version.projectIds().getFirst(),commit);
        var warnings=new ArrayList<String>();
        if (!version.missingProjectIds().isEmpty()) warnings.add("部分模块缺少类型索引；本次仍读取同一提交的目录和文件，相关契约覆盖需确认");
        warnings.add("源码按模型计划逐项读取；只覆盖已读取文件。未读取的文件、动态部署配置和运行时凭据不能视为已分析。");
        return new Inventory(key,scope.name(),branch,commit,null,List.copyOf(modules.values()),files,List.copyOf(warnings));
    }

    public record ExploreRequest(String repositoryKey,String branch,String commitId,io.yuan.octopus.infra.common.SourceExploration.Options options) {}
    public record FileRead(io.yuan.octopus.infra.common.SourceExploration.File file,EndpointContractService.SourceEvidence evidence) {}
    private io.yuan.octopus.infra.common.SourceExploration.Target target(ExploreRequest request) {
        if(request==null || request.options()==null)throw new IllegalArgumentException("缺少工具参数");
        if(request.commitId()==null || !request.commitId().matches("[a-fA-F0-9]{40}"))throw new IllegalArgumentException("需要完整提交编号");
        scopes.scopes().stream().filter(s->s.key().equals(request.repositoryKey())).findFirst().orElseThrow(()->new IllegalArgumentException("仓库不存在"));
        var version=scopes.versions(request.repositoryKey(),request.branch(),null).stream().filter(v->v.commitId().equals(request.commitId())).findFirst().orElseThrow(()->new IllegalArgumentException("尚未分析此提交"));
        return new io.yuan.octopus.infra.common.SourceExploration.Target(version.projectIds().getFirst(),request.commitId(),request.options());
    }
    public io.yuan.octopus.infra.common.SourceExploration.Tree tree(ExploreRequest request) {
        var result=source.explore("tree",target(request),io.yuan.octopus.infra.common.SourceExploration.Tree.class);
        if(!request.commitId().equals(result.commitId()))throw new IllegalStateException("目录版本不匹配");return result;
    }
    public io.yuan.octopus.infra.common.SourceExploration.Search search(ExploreRequest request) {
        var result=source.explore("search",target(request),io.yuan.octopus.infra.common.SourceExploration.Search.class);
        if(!request.commitId().equals(result.commitId()))throw new IllegalStateException("搜索版本不匹配");return result;
    }
    public FileRead readFile(ExploreRequest request) {
        var target=target(request);var result=source.explore("file",target,io.yuan.octopus.infra.common.SourceExploration.File.class);
        if(!request.commitId().equals(result.commitId()) || !request.options().path().equals(result.path()))throw new IllegalStateException("源码版本或路径不匹配");
        EndpointContractService.SourceEvidence evidence=null;
        if(result.status().equals("OK") && !result.text().isEmpty()) {
            String id=UUID.nameUUIDFromBytes((request.repositoryKey()+":"+request.commitId()+":"+result.path()+":"+result.startLine()+":"+result.endLine()+":"+result.text()).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            long owner=scopes.scopes().stream().filter(s->s.key().equals(request.repositoryKey())).findFirst().orElseThrow().modules().stream()
                    .filter(m->m.modulePath().equals(".") || m.modulePath().isEmpty() || result.path().startsWith(m.modulePath()+"/"))
                    .max(Comparator.comparingInt(m->m.modulePath().length())).map(RepositoryScopeService.Module::projectId).orElse(target.projectId());
            evidence=new EndpointContractService.SourceEvidence(id,owner,request.commitId(),result.path(),result.startLine(),result.endLine(),"SOURCE_LINES",result.text(),result.truncated());
        }
        return new FileRead(result,evidence);
    }

    public List<EndpointContractService.SourceEvidence> read(ReadRequest request) {
        if(request.files()==null || request.files().isEmpty() || request.files().size()>6 || new HashSet<>(request.files()).size()!=request.files().size()) throw new IllegalArgumentException("每次读取一至六个不同文件");
        var index=inventory(request.repositoryKey(),request.branch(),request.commitId(),request.environment());
        if(!index.files().containsAll(request.files())) throw new IllegalArgumentException("文件不属于所选仓库提交");
        var result=new ArrayList<EndpointContractService.SourceEvidence>();
        var parser=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
        for(String file:request.files()) {
            // Membership in the Git tree also excludes absolute paths, traversal and symlink targets.
            var owner=index.modules().stream().filter(m->m.modulePath().equals(".") || file.startsWith(m.modulePath()+"/"))
                    .max(Comparator.comparingInt(m->m.modulePath().length())).orElse(index.modules().getFirst());
            boolean supported=file.endsWith(".java") || file.endsWith("pom.xml") || file.endsWith(".yml") || file.endsWith(".yaml") || file.endsWith(".json") || file.endsWith(".properties");
            var texts=supported?source.fetchBatch(owner.projectId(),request.commitId(),List.of(new GitMethodSourceClient.SourceItem(file,1,4000))):List.of("");
            if(texts.isEmpty() || texts.getFirst()==null) throw new IllegalStateException("所选文件暂不可读取");
            String raw=texts.getFirst(), safe; String kind="REPOSITORY_CODE";
            if(file.endsWith(".java")) {
                var parsed=parser.parse(raw).getResult();
                if(parsed.isPresent())safe=ModelSourceSanitizer.sanitizeRepository(parsed.get());
                else {safe="源码未能解析，不能据此得出实现结论";kind="UNSUPPORTED";}
            }
            else if(file.endsWith("pom.xml")) { safe=RepositoryBackgroundService.dependencies(raw); kind="MODULE_DEPENDENCIES"; }
            else if(file.endsWith(".yml") || file.endsWith(".yaml") || file.endsWith(".json") || file.endsWith(".properties")) {
                safe=new com.google.gson.Gson().toJson(Map.of("configuration",ConfigurationEvidence.project(raw,file.endsWith(".properties")),"routeProjection",file.endsWith(".properties")?"":RepositoryBackgroundService.routes(raw))); kind="CONFIG_SCHEMA";
            }
            else { safe="当前安全读取器不支持此文件类型；只知道文件存在，内容尚未分析"; kind="UNSUPPORTED"; }
            boolean truncated=raw.lines().count()>=4000 || safe.length()>14000;
            safe=safe.substring(0,Math.min(14000,safe.length()));
            String id=UUID.nameUUIDFromBytes((request.commitId()+":"+file).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
            result.add(new EndpointContractService.SourceEvidence(id,owner.projectId(),request.commitId(),file,1,(int)Math.max(1,raw.lines().count()),kind,safe,truncated));
            if(truncated && file.endsWith(".java"))parser.parse(raw).getResult().ifPresent(unit->{
                String methods=unit.findAll(com.github.javaparser.ast.body.CallableDeclaration.class).stream()
                        .map(m->(com.github.javaparser.ast.body.CallableDeclaration<?>)m)
                        .map(m->file+"#"+m.getNameAsString()+" (lines "+m.getBegin().map(p->p.line).orElse(1)+"-"+m.getEnd().map(p->p.line).orElse(1)+")")
                        .distinct().collect(java.util.stream.Collectors.joining("\n"));
                result.add(new EndpointContractService.SourceEvidence(id+"-methods",owner.projectId(),request.commitId(),file,1,
                        (int)Math.max(1,raw.lines().count()),"SOURCE_INDEX",methods.substring(0,Math.min(10000,methods.length())),methods.length()>10000));
            });
        }
        return result;
    }
    /** Targeted reads keep original source coordinates and reach methods beyond the file preview. */
    public List<EndpointContractService.SourceEvidence> readMethods(MethodRequest request) {
        if(request.targets()==null || request.targets().isEmpty() || request.targets().size()>3
                || new HashSet<>(request.targets()).size()!=request.targets().size())throw new IllegalArgumentException("每次读取一至三个不同方法");
        var index=inventory(request.repositoryKey(),request.branch(),request.commitId(),null);
        var result=new ArrayList<EndpointContractService.SourceEvidence>();
        var parser=new JavaParser(new ParserConfiguration().setLanguageLevel(ParserConfiguration.LanguageLevel.BLEEDING_EDGE));
        for(String target:request.targets()) {
            if(target==null || !target.matches(".+\\.java#[A-Za-z_$][A-Za-z0-9_$]*"))throw new IllegalArgumentException("方法格式应为文件路径#方法名");
            String file=target.substring(0,target.lastIndexOf('#')),name=target.substring(target.lastIndexOf('#')+1);
            if(!index.files().contains(file))throw new IllegalArgumentException("文件不属于所选仓库提交");
            var owner=index.modules().stream().filter(m->m.modulePath().equals(".") || file.startsWith(m.modulePath()+"/"))
                    .max(Comparator.comparingInt(m->m.modulePath().length())).orElse(index.modules().getFirst());
            var texts=source.fetchBatch(owner.projectId(),request.commitId(),List.of(new GitMethodSourceClient.SourceItem(file,1,4000)));
            if(texts.isEmpty() || texts.getFirst()==null)throw new IllegalStateException("所选文件暂不可读取");
            var parsed=parser.parse(texts.getFirst());
            if(!parsed.isSuccessful())throw new IllegalArgumentException("源码无法完整解析，无法按方法取证；请记录覆盖缺口");
            var methods=parsed.getResult().orElseThrow().findAll(com.github.javaparser.ast.body.CallableDeclaration.class).stream()
                    .map(m->(com.github.javaparser.ast.body.CallableDeclaration<?>)m)
                    .filter(m->m.getNameAsString().equals(name)).toList();
            if(methods.isEmpty())throw new IllegalArgumentException("所选文件中未找到方法，请使用源码索引中的方法名");
            if(methods.size()>8)throw new IllegalArgumentException("方法重载过多，请缩小取证范围");
            for(var method:methods) {
                int start=method.getBegin().orElseThrow().line,end=method.getEnd().orElseThrow().line;
                String safe=ModelSourceSanitizer.sanitizeRepository(method.clone());
                String id=UUID.nameUUIDFromBytes((request.commitId()+":"+target+":"+start+":"+end).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                result.add(new EndpointContractService.SourceEvidence(id,owner.projectId(),request.commitId(),file,start,end,"METHOD_CODE",
                        safe.substring(0,Math.min(14000,safe.length())),safe.length()>14000));
                var names=new HashSet<String>();
                method.findAll(com.github.javaparser.ast.expr.NameExpr.class).forEach(n->names.add(n.getNameAsString()));
                method.findAll(com.github.javaparser.ast.expr.FieldAccessExpr.class).forEach(n->names.add(n.getNameAsString()));
                method.findAncestor(com.github.javaparser.ast.body.TypeDeclaration.class).ifPresent(type->{
                    for(var field:((com.github.javaparser.ast.body.TypeDeclaration<?>)type).getFields()) {
                        if(field.getVariables().stream().noneMatch(v->names.contains(v.getNameAsString())))continue;
                        int fieldStart=field.getBegin().orElseThrow().line,fieldEnd=field.getEnd().orElseThrow().line;
                        String fieldId=UUID.nameUUIDFromBytes((request.commitId()+":"+file+":field:"+fieldStart+":"+fieldEnd).getBytes(java.nio.charset.StandardCharsets.UTF_8)).toString();
                        if(result.stream().anyMatch(e->e.id().equals(fieldId)))continue;
                        String text=ModelSourceSanitizer.sanitizeRepository(field.clone());
                        result.add(new EndpointContractService.SourceEvidence(fieldId,owner.projectId(),request.commitId(),file,fieldStart,fieldEnd,"FIELD_CODE",
                                text.substring(0,Math.min(14000,text.length())),text.length()>14000));
                    }
                });
            }
        }
        return result;
    }
    static List<String> configurationKeys(String text) {
        var options=new org.yaml.snakeyaml.LoaderOptions();options.setCodePointLimit(200000);options.setMaxAliasesForCollections(20);
        var result=new ArrayList<String>();
        try { keys(new org.yaml.snakeyaml.Yaml(new org.yaml.snakeyaml.constructor.SafeConstructor(options)).load(text),"",result,0); }
        catch(RuntimeException e){result.add("配置无法安全解析，内容未提供");}
        return result;
    }
    private static void keys(Object value,String prefix,List<String> result,int depth) {
        if(depth>12 || result.size()>=500)return;
        if(value instanceof Map<?,?> map)for(var entry:map.entrySet()) {
            String key=String.valueOf(entry.getKey());if(!key.matches("[A-Za-z_][A-Za-z0-9_.-]{0,100}"))continue;
            String path=prefix.isEmpty()?key:prefix+"."+key;
            if(result.size()>=500)return;result.add(path);keys(entry.getValue(),path,result,depth+1);
        } else if(value instanceof List<?> list && !list.isEmpty())keys(list.getFirst(),prefix+"[]",result,depth+1);
    }
}
