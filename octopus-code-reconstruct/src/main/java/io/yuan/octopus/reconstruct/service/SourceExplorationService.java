package io.yuan.octopus.reconstruct.service;

import io.yuan.octopus.infra.common.SourceExploration.*;
import org.eclipse.jgit.lib.*;
import org.eclipse.jgit.revwalk.RevWalk;
import org.eclipse.jgit.treewalk.TreeWalk;
import org.springframework.stereotype.Service;
import com.google.re2j.Pattern;
import java.nio.ByteBuffer;
import java.nio.charset.*;
import java.security.MessageDigest;
import java.util.*;

/** Reads immutable Git objects, including text without a language/type index. Never checks out a commit. */
@Service
public class SourceExplorationService {
    private static final int MAX_BLOB=8*1024*1024, MAX_TEXT=24000, SEARCH_FILES=400;
    private final GitSourceProvider provider;
    public SourceExplorationService(GitSourceProvider provider) { this.provider=provider; }
    private record Blob(String path, String kind, ObjectId id) {}
    private record Text(String status, List<String> lines, long bytes) {}

    private Repository repository(Target target) {
        if(target==null || target.projectId()<=0 || target.commitId()==null || !target.commitId().matches("[a-fA-F0-9]{40}") || target.options()==null)
            throw new IllegalArgumentException("需要项目、完整提交编号和工具参数");
        var repository=provider.getRepository(target.projectId());
        if(repository==null)throw new IllegalStateException("仓库不可读取");
        return repository;
    }
    private List<Blob> blobs(Repository repo,String commit) {
        try(var rev=new RevWalk(repo);var tree=new TreeWalk(repo)) {
            tree.addTree(rev.parseCommit(ObjectId.fromString(commit)).getTree());tree.setRecursive(true);
            var result=new ArrayList<Blob>();
            while(tree.next()) {
                var mode=tree.getFileMode(0);
                String kind=mode.equals(FileMode.SYMLINK)?"SYMLINK":mode.equals(FileMode.GITLINK)?"SUBMODULE":"FILE";
                result.add(new Blob(tree.getPathString(),kind,tree.getObjectId(0).copy()));
            }
            result.sort(Comparator.comparing(Blob::path));return result;
        } catch(java.io.IOException e) {throw new IllegalStateException("指定提交目录不可读取",e);}
    }
    private static String path(String value) {
        if(value==null || value.isEmpty() || value.equals("."))return "";
        if(value.length()>2048 || value.startsWith("/") || value.contains("\\") || value.indexOf('\0')>=0
                || Arrays.stream(value.split("/",-1)).anyMatch(s->s.equals("..") || s.equals(".")))
            throw new IllegalArgumentException("路径必须为仓库内的相对路径");
        return value.replaceAll("/+$","");
    }
    private static int number(Integer n,int fallback,int min,int max,String name) {
        int value=n==null?fallback:n;
        if(value<min || value>max)throw new IllegalArgumentException(name+" 范围为 "+min+"–"+max);
        return value;
    }
    private static boolean inside(String file,String path) {return path.isEmpty() || file.equals(path) || file.startsWith(path+"/");}
    private static void exists(List<Blob> blobs,String path) {
        if(!path.isEmpty() && blobs.stream().noneMatch(b->inside(b.path(),path)))throw new IllegalArgumentException("路径不属于所选提交");
    }
    public Tree tree(Target target) {
        var repo=repository(target);var o=target.options();var path=path(o.path());var blobs=blobs(repo,target.commitId());exists(blobs,path);
        int depth=number(o.depth(),1,1,8,"depth"),offset=number(o.offset(),0,0,Integer.MAX_VALUE,"offset"),limit=number(o.limit(),100,1,200,"limit");
        var entries=new TreeMap<String,String>();
        for(var b:blobs)if(inside(b.path(),path)) {
            if(b.path().equals(path)){entries.put(b.path(),b.kind());continue;}
            String rest=path.isEmpty()?b.path():b.path().substring(path.length()+1);var parts=rest.split("/");
            for(int i=1;i<=Math.min(depth,parts.length);i++) {
                String name=(path.isEmpty()?"":path+"/")+String.join("/",Arrays.copyOf(parts,i));
                entries.put(name,i<parts.length?"DIRECTORY":b.kind());
            }
        }
        var all=entries.entrySet().stream().map(e->new Entry(e.getKey(),e.getValue())).toList();
        int end=(int)Math.min((long)offset+limit,all.size());
        return new Tree(target.commitId(),path,all.subList(Math.min(offset,all.size()),end),all.size(),end<all.size()?end:null,end<all.size());
    }
    private Text text(Repository repo,Blob blob) {
        if(!blob.kind().equals("FILE"))return new Text(blob.kind(),List.of(),0);
        try {
            var loader=repo.open(blob.id(),Constants.OBJ_BLOB);
            if(loader.getSize()>MAX_BLOB)return new Text("TOO_LARGE",List.of(),loader.getSize());
            byte[] raw=loader.getBytes(MAX_BLOB);
            for(byte b:raw)if(b==0)return new Text("BINARY",List.of(),raw.length);
            var decoder=StandardCharsets.UTF_8.newDecoder().onMalformedInput(CodingErrorAction.REPORT).onUnmappableCharacter(CodingErrorAction.REPORT);
            String content=decoder.decode(ByteBuffer.wrap(raw)).toString();
            return new Text("OK",content.lines().toList(),raw.length);
        } catch(CharacterCodingException e) {return new Text("NON_UTF8",List.of(),0);}
        catch(java.io.IOException e) {return new Text("UNREADABLE",List.of(),0);}
    }
    public File read(Target target) {
        var repo=repository(target);var o=target.options();String path=path(o.path());
        int start=number(o.startLine(),1,1,Integer.MAX_VALUE,"startLine");
        int end=number(o.endLine(),(int)Math.min(Integer.MAX_VALUE,(long)start+199),start,(int)Math.min(Integer.MAX_VALUE,(long)start+499),"endLine");
        var blob=blobs(repo,target.commitId()).stream().filter(b->b.path().equals(path)).findFirst().orElseThrow(()->new IllegalArgumentException("文件不属于所选提交"));
        var text=text(repo,blob);
        if(!text.status().equals("OK"))return new File(target.commitId(),path,text.status(),start,start-1,0,null,"",false,List.of("未读取文件内容："+text.status()));
        var lines=text.lines();var output=new ArrayList<String>();var warnings=new ArrayList<String>();int chars=0,at=Math.min(start-1,lines.size());
        while(at<Math.min(end,lines.size())) {
            String line=lines.get(at);
            if(chars+line.length()+1>MAX_TEXT && !output.isEmpty())break;
            if(line.length()>MAX_TEXT) {line=line.substring(0,MAX_TEXT);warnings.add("第 "+(at+1)+" 行超过单次文本限制，仅展示行首");}
            output.add(line);chars+=line.length()+1;at++;
        }
        if(start>lines.size() && !lines.isEmpty())warnings.add("起始行超出文件末尾");
        return new File(target.commitId(),path,"OK",start,output.isEmpty()?start-1:at,lines.size(),at<lines.size()?at+1:null,
                String.join("\n",output),at<lines.size() || !warnings.isEmpty(),List.copyOf(warnings));
    }
    public Search search(Target target) {
        var repo=repository(target);var o=target.options();String path=path(o.path());
        if(o.query()==null || o.query().isEmpty() || o.query().length()>500)throw new IllegalArgumentException("query 需要 1–500 个字符");
        int limit=number(o.limit(),40,1,100,"limit");
        Pattern pattern;
        try {pattern=Pattern.compile(Boolean.TRUE.equals(o.regex())?o.query():Pattern.quote(o.query()),Boolean.FALSE.equals(o.caseSensitive())?Pattern.CASE_INSENSITIVE:0);}
        catch(com.google.re2j.PatternSyntaxException e){throw new IllegalArgumentException("正则表达式无效："+e.getMessage());}
        var glob=glob(o.glob());var all=blobs(repo,target.commitId());exists(all,path);
        var candidates=all.stream().filter(b->inside(b.path(),path) && glob.matcher(b.path()).matches()).toList();
        String fingerprint=hash(target.projectId()+":"+target.commitId()+":"+path+":"+o.query()+":"+o.regex()+":"+o.caseSensitive()+":"+o.glob());
        int index=0,line=0;
        if(o.cursor()!=null && !o.cursor().isBlank()) {
            try {
                var parts=new String(Base64.getUrlDecoder().decode(o.cursor()),StandardCharsets.UTF_8).split(":");
                if(parts.length!=3 || !parts[0].equals(fingerprint))throw new IllegalArgumentException();
                index=Integer.parseInt(parts[1]);line=Integer.parseInt(parts[2]);
                if(index<0 || index>candidates.size() || line<0)throw new IllegalArgumentException();
            } catch(RuntimeException e) {throw new IllegalArgumentException("搜索游标无效或不属于本次查询");}
        }
        var matches=new ArrayList<Match>();var skipped=new ArrayList<Skipped>();int scanned=0,chars=0;long bytes=0,deadline=System.nanoTime()+8_000_000_000L;
        outer: while(index<candidates.size()) {
            if(scanned>=SEARCH_FILES || bytes>=16*1024*1024 || System.nanoTime()>deadline)break;
            var blob=candidates.get(index);var text=text(repo,blob);scanned++;bytes+=Math.min(text.bytes(),MAX_BLOB);
            if(!text.status().equals("OK")) {skipped.add(new Skipped(blob.path(),text.status()));index++;line=0;continue;}
            var lines=text.lines();
            for(;line<lines.size();line++) {
                if(System.nanoTime()>deadline)break outer;
                if(pattern.matcher(lines.get(line)).find()) {
                    int from=Math.max(0,line-2),to=Math.min(lines.size(),line+3);String context=String.join("\n",lines.subList(from,to));
                    if(chars+Math.min(context.length(),4000)>MAX_TEXT && !matches.isEmpty())break outer;
                    matches.add(new Match(blob.path(),line+1,from+1,context.substring(0,Math.min(context.length(),4000)),context.length()>4000));chars+=Math.min(context.length(),4000);
                    if(matches.size()>=limit){line++;if(line>=lines.size()){index++;line=0;}break outer;}
                }
            }
            index++;line=0;
        }
        String next=index<candidates.size()?Base64.getUrlEncoder().withoutPadding().encodeToString((fingerprint+":"+index+":"+line).getBytes(StandardCharsets.UTF_8)):null;
        return new Search(target.commitId(),List.copyOf(matches),candidates.size(),scanned,List.copyOf(skipped),next,next==null);
    }
    private static Pattern glob(String glob) {
        if(glob==null || glob.isBlank())return Pattern.compile(".*");
        if(glob.length()>500)throw new IllegalArgumentException("glob 过长");
        var regex=new StringBuilder("^");
        for(int i=0;i<glob.length();i++) {
            char c=glob.charAt(i);
            if(c=='*' && i+1<glob.length() && glob.charAt(i+1)=='*') {
                i++;if(i+1<glob.length() && glob.charAt(i+1)=='/'){i++;regex.append("(?:.*/)?");}else regex.append(".*");
            } else if(c=='*')regex.append("[^/]*");else if(c=='?')regex.append("[^/]");else regex.append(Pattern.quote(String.valueOf(c)));
        }
        return Pattern.compile(regex.append('$').toString());
    }
    private static String hash(String value) {
        try{return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));}
        catch(java.security.NoSuchAlgorithmException e){throw new IllegalStateException(e);}
    }
}
