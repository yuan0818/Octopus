import groovy.json.JsonSlurper
import groovy.json.JsonOutput
import io.yuan.octopus.verification.ResponseVerificationRuntime
import io.yuan.octopus.verification.ExecutionEvidence

try {
    def spec = new JsonSlurper().parseText(new String(Base64.decoder.decode(Parameters), 'UTF-8'))
    def response = vars.getObject('oct.httpResponse')
    if(response == null || response.callId != spec.callId) throw new IllegalStateException('Missing current HTTP response')
    def recorder = new ExecutionEvidence(vars.getObject('oct.context') ?: [:], spec.sensitiveContextKeys, [:])
    def destination = props.getProperty('octopus.requestEvidenceFile')
    def policy = ExecutionEvidence.Policy.from(props)
    def attempts = []; def attemptCount = 0
    def observer = { attempt ->
        attemptCount++; attempt.query.checkIds = [spec.checkId]
        if(attempts.size() < 500) {
            try { attempts.add(recorder.datastoreAttempt(destination, policy, attempt)) }
            catch(Exception ignored) { attempts.add([status:'CAPTURE_ERROR',resultPresent:false]) }
        }
    } as java.util.function.Consumer
    def result = ResponseVerificationRuntime.verify(JsonOutput.toJson(spec.plan), props.getProperty('octopus.connectionsFile'), spec.connectionKeys,
        vars.getObject('oct.context') ?: [:], response.document, response.decoded, observer)
    SampleResult.setSuccessful(result.success()); SampleResult.setResponseCode(result.code()); SampleResult.setResponseMessage(result.message())
    def checks = [[id:spec.checkId,kind:'DATASTORE_RESPONSE',path:'$',expected:result.expected(),actual:result.actual(),actualPresent:response.decoded,
        result:result.success()?'PASS':result.code()=='VERIFY_MISMATCH'?'FAIL':'ERROR',detail:result.message(),expectedSource:'DATASTORE',observationAttempt:attemptCount]]
    result.differences().eachWithIndex { d,i ->
        checks.add([id:spec.checkId+':diff:'+i,kind:'RESPONSE_DIFF',path:d.path(),expected:d.expected(),actual:d.actual(),actualPresent:d.actualPresent(),expectedPresent:d.expectedPresent(),
            result:'FAIL',detail:d.reason()+' · expectedPresent='+d.expectedPresent()+' · actualPresent='+d.actualPresent(),expectedSource:'DATASTORE',observationAttempt:attemptCount])
    }
    result.equivalences().eachWithIndex { d,i ->
        checks.add([id:spec.checkId+':equivalence:'+i,kind:'NULL_EQUIVALENT',path:d.path(),expected:d.expected(),actual:d.actual(),actualPresent:d.actualPresent(),expectedPresent:d.expectedPresent(),
            result:'PASS',detail:d.reason(),expectedSource:'DATASTORE',observationAttempt:attemptCount])
    }
    try {
        recorder.write(destination,SampleResult.getSampleLabel(),SampleResult.getStartTime(),ctx.getThread().getThreadName(),
            [checks:recorder.checks(destination,policy,checks),datastore:[attemptCount:attemptCount,omittedAttempts:attemptCount-attempts.size(),attempts:attempts,checkIds:[spec.checkId]]])
    } catch(Exception | LinkageError ignored) {}
} catch(Exception | LinkageError ignored) {
    SampleResult.setSuccessful(false); SampleResult.setResponseCode('VERIFY_ERROR'); SampleResult.setResponseMessage('Full response verification unavailable')
}
SampleResult.setResponseData('', 'UTF-8')
if(!SampleResult.isSuccessful() && vars.getObject('oct.flowRunState') != null && vars.get('oct.isCleanup') != 'true') {
    synchronized(props) {
        vars.getObject('oct.flowRunState').failed = true
        if(SampleResult.getResponseCode() == 'VERIFY_MISMATCH') vars.getObject('oct.flowRunState').businessFailed = true
    }
}
