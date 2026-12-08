package io.yuan.octopus.verification;

import java.util.*;
import java.util.function.Consumer;
import static io.yuan.octopus.verification.ResponseVerification.*;

/** Executes every bounded read once per observation, then compares the entire HTTP document. */
public final class ResponseVerificationRuntime {
    private ResponseVerificationRuntime() {}
    public static Result verify(String json,String file,Map<String,String> keys,Map<String,?> context,Object response,boolean decoded,Consumer<Map<String,Object>> observer) {
        try {
            var plan=parse(json);
            if(!decoded)return new Result(false,"VERIFY_MISMATCH","API response is not valid JSON",null,null,List.of(new Difference("$","INVALID_JSON",null,null,true,false)));
            long deadline=System.nanoTime()+plan.timeoutMillis()*1_000_000L;int poll=0;
            do {
                poll++;var documents=new LinkedHashMap<String,Object>();
                for(var read:plan.reads()) {
                    var query=read.query();var settings=VerificationRuntime.settings(file,keys.get(read.id()));
                    VerificationRuntime.validateConnection(settings,read.kind());
                    var attempt=new LinkedHashMap<String,Object>();var info=VerificationRuntime.queryEvidence(query,settings,context);
                    info.put("readId",read.id());info.put("observation",poll);info.put("comparisonKind","FULL_API_RESPONSE");
                    attempt.put("query",info);attempt.put("startedAt",java.time.Instant.now().toString());long started=System.nanoTime();
                    try {
                        Object document,raw;
                        if(read.sql()!=null){document=VerificationRuntime.sql(query,settings,context);raw=document;}
                        else {var result=VerificationRuntime.redisRead(query,settings,context);document=result.document();raw=result.raw();}
                        documents.put(read.id(),document);attempt.put("result",raw);attempt.put("resultPresent",true);attempt.put("status","RETURNED");
                    } catch(Exception | LinkageError ex) {
                        attempt.put("status","ERROR");attempt.put("resultPresent",false);attempt.put("errorType",ex.getClass().getSimpleName());throw ex;
                    } finally {
                        attempt.put("elapsedMillis",(System.nanoTime()-started)/1_000_000);
                        try {observer.accept(attempt);}catch(RuntimeException ignored) {}
                    }
                }
                Result result;
                try {
                    var expected=assemble(plan,documents);var differences=compare(plan,expected,response);
                    result=new Result(differences.isEmpty(),differences.isEmpty()?"200":"VERIFY_MISMATCH",differences.isEmpty()?"Full API response matches datastore":"Full API response differs at "+differences.size()+" locations",expected,response,differences);
                } catch(Cardinality ex) {result=new Result(false,"VERIFY_MISMATCH",ex.getMessage(),null,response,List.of(new Difference("$","ROW_CARDINALITY",null,null,true,true)));}
                if(result.success() || System.nanoTime()>=deadline)return result;
                Thread.sleep(Math.min(250,Math.max(1,(deadline-System.nanoTime())/1_000_000)));
            } while(!Thread.currentThread().isInterrupted());
        } catch(InterruptedException ex){Thread.currentThread().interrupt();}
        catch(Exception | LinkageError ignored) {}
        return new Result(false,"VERIFY_ERROR","Full response verification unavailable: check schema, mapping, connections and observation limits",null,null,List.of());
    }
}
