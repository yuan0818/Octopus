package io.yuan.octopus.scenario.testing;

import io.yuan.octopus.verification.VerificationPlan;
import org.junit.jupiter.api.Test;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;
import static io.yuan.octopus.scenario.testing.DatastoreBusinessEvaluationTest.*;

class DatastoreBusinessScoringTest {
    final Task version=new Task("task-version","detail","c1","version","analysis_task",false,"commit_id","$.rows[0].commit_id","EQ","expected.commit","abc","wrong");
    VerificationPlan count(String idSource,String idValue,String operator,Object expected) {
        return new VerificationPlan("SQL",new VerificationPlan.Source("r","m","s"),"version",
            new VerificationPlan.Sql("analysis_task",List.of(),true,List.of(
                new VerificationPlan.Filter("id","EQ",new VerificationPlan.Value(idSource,idValue)),
                new VerificationPlan.Filter("commit_id","EQ",new VerificationPlan.Value("context","expected.commit")))),null,null,
            new VerificationPlan.Expectation("$.rows[0].count",operator,new VerificationPlan.Value("literal",expected)),1000);
    }
    @Test void primaryKeyCountEquivalentAcceptedButVacuousOrUnscopedCountsRejected() {
        assertTrue(semanticIssues(version,count("context","task.id","EQ",1)).isEmpty());
        assertFalse(semanticIssues(version,count("context","task.id","GE",0)).isEmpty());
        assertFalse(semanticIssues(version,count("context","another.id","EQ",1)).isEmpty());
        assertFalse(semanticIssues(version,count("context","task.id","EQ","1")).isEmpty());
    }
    @Test void missingResourceCannotAdvertiseSuccessfulResponseOutput() {
        var missing=new Task("missing-task-count","missing","T02-C2","missing","analysis_task",true,null,"$.rows[0].count","EQ","expected.count",0,1);
        assertEquals(Map.of("expected.count","integer"),availableVariables(missing));
        assertEquals("integer",availableVariables(version).get("task.id"));
    }
}
