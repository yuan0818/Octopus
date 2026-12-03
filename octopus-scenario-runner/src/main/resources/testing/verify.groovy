import groovy.json.JsonSlurper
import groovy.json.JsonOutput

// Only this trusted template executes. The LLM's output remains JSON data.
try {
    def spec = new JsonSlurper().parseText(new String(Base64.decoder.decode(Parameters), 'UTF-8'))
    def runtime = Class.forName('io.yuan.octopus.verification.VerificationRuntime')
    def markers = vars.getObject('oct.observationMarkers')
    if (markers == null) { markers = [:]; vars.putObject('oct.observationMarkers', markers) }
    def plan = JsonOutput.toJson(spec.plan)
    def file = props.getProperty('octopus.connectionsFile')
    def result = spec.capture ? runtime.capture(plan, file, spec.connectionKey, markers, spec.markerKey)
        : runtime.verify(plan, file, spec.connectionKey, vars.getObject('oct.context'), markers, spec.markerKey)
    SampleResult.setSuccessful(result.success())
    SampleResult.setResponseCode(result.code())
    SampleResult.setResponseMessage(result.message())
    if (!spec.capture) {
        try {
            def observation = result.observation()
            def recorder = new io.yuan.octopus.verification.ExecutionEvidence(vars.getObject('oct.context') ?: [:], spec.sensitiveContextKeys, [:])
            def check = [id: spec.checkId, kind: spec.plan.kind, path: spec.plan.expect.path,
                         expected: observation?.expected(), actual: observation?.actual(), actualPresent: observation?.actualPresent() ?: false,
                         result: result.success() ? 'PASS' : result.code() == 'VERIFY_MISMATCH' ? 'FAIL' : 'ERROR',
                         detail: spec.plan.description + ' · ' + result.message()]
            def destination = props.getProperty('octopus.requestEvidenceFile')
            recorder.write(destination, SampleResult.getSampleLabel(), SampleResult.getStartTime(), ctx.getThread().getThreadName(), [checks: recorder.checks(destination, io.yuan.octopus.verification.ExecutionEvidence.Policy.from(props), [check])])
        } catch (Exception | LinkageError ignored) { }
    }
    // Values only enter the redacted evidence file, never JTL or JMeter logs.
    SampleResult.setResponseData('', 'UTF-8')
} catch (Exception | LinkageError ignored) {
    SampleResult.setSuccessful(false)
    SampleResult.setResponseCode('VERIFY_ERROR')
    SampleResult.setResponseMessage('Datastore verification extension unavailable')
}

if (!SampleResult.isSuccessful() && vars.getObject('oct.flowRunState') != null) {
    synchronized(props) {
        if(vars.get('oct.isCleanup') != 'true') vars.getObject('oct.flowRunState').failed = true
    }
}

if(SampleResult.getResponseCode()=='VERIFY_MISMATCH' && vars.getObject('oct.flowRunState') != null && vars.get('oct.isCleanup') != 'true') { synchronized(props) {vars.getObject('oct.flowRunState').businessFailed=true} }
