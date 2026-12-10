package io.yuan.octopus.verification;

import java.util.*;
import java.util.function.Consumer;
import static io.yuan.octopus.verification.ResponseVerification.*;

/** Executes every bounded read once per observation, then compares the entire HTTP document. */
public final class ResponseVerificationRuntime {
    @FunctionalInterface interface Reader { Object read(Read read,int observation) throws Exception; }
    private ResponseVerificationRuntime() {}
    public static Result verify(String json,String file,Map<String,String> keys,Map<String,?> context,Object response,boolean decoded,Consumer<Map<String,Object>> observer) {
        try {
            var plan=parse(json);
            if(!decoded)return new Result(false,"VERIFY_MISMATCH","API response is not valid JSON",null,null,List.of(new Difference("$","INVALID_JSON",null,null,true,false)));
            return observe(plan,response,(read,poll)->{
                    var query=read.query();var settings=VerificationRuntime.settings(file,keys.get(read.id()));
                    VerificationRuntime.validateConnection(settings,read.kind());
                    var attempt=new LinkedHashMap<String,Object>();var info=VerificationRuntime.queryEvidence(query,settings,context);
                    info.put("readId",read.id());info.put("observation",poll);info.put("comparisonKind","FULL_API_RESPONSE");
                    attempt.put("query",info);attempt.put("startedAt",java.time.Instant.now().toString());long started=System.nanoTime();
                    try {
                        Object document,raw;
                        if(read.sql()!=null){document=VerificationRuntime.sql(query,settings,context);raw=document;}
                        else {var result=VerificationRuntime.redisRead(query,settings,context);document=result.document();raw=result.raw();}
                        attempt.put("result",raw);attempt.put("resultPresent",true);attempt.put("status","RETURNED");
                        return document;
                    } catch(Exception | LinkageError ex) {
                        attempt.put("status","ERROR");attempt.put("resultPresent",false);attempt.put("errorType",ex.getClass().getSimpleName());throw ex;
                    } finally {
                        attempt.put("elapsedMillis",(System.nanoTime()-started)/1_000_000);
                        try {observer.accept(attempt);}catch(RuntimeException ignored) {}
                    }
            });
        } catch(InterruptedException ex){Thread.currentThread().interrupt();}
        catch(Exception | LinkageError ignored) {}
        return new Result(false,"VERIFY_ERROR","Full response verification unavailable: check schema, mapping, connections and observation limits",null,null,List.of());
    }

    static Result observe(Plan plan,Object response,Reader reader) throws Exception {
        long deadline=System.nanoTime()+plan.timeoutMillis()*1_000_000L;int poll=0;
        do {
            poll++;var documents=new LinkedHashMap<String,Object>();
            for(var read:plan.reads())documents.put(read.id(),reader.read(read,poll));
            Result result;
            try {
                var expected=assemble(plan,documents);var comparison=compareDetailed(plan,expected,response);var differences=comparison.differences();
                String message=differences.isEmpty()?"Full API response matches datastore":"Full API response differs at "+differences.size()+" locations";
                if(!comparison.equivalences().isEmpty())message+="; explicit null omission equivalences applied: "+comparison.equivalences().size();
                result=new Result(differences.isEmpty(),differences.isEmpty()?"200":"VERIFY_MISMATCH",message,expected,response,differences,comparison.equivalences());
            } catch(Cardinality ex) {result=new Result(false,"VERIFY_MISMATCH",ex.getMessage(),null,response,List.of(new Difference("$","ROW_CARDINALITY",null,null,true,true)));}
            if(result.success() || !VerificationRetry.awaitNext(plan.retry(),poll,deadline))return result;
        } while(!Thread.currentThread().isInterrupted());
        throw new InterruptedException("Verification interrupted");
    }
}
