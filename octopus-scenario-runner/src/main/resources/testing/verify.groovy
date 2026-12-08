import groovy.json.JsonSlurper
import groovy.json.JsonOutput

// Only this trusted template executes. The LLM's output remains JSON data.
try {
    def spec = new JsonSlurper().parseText(new String(Base64.decoder.decode(Parameters), 'UTF-8'))
    def runtime = Class.forName('io.yuan.octopus.verification.VerificationRuntime')
    def markers = vars.getObject('oct.observationMarkers')
    if (markers == null) { markers = [:]; vars.putObject('oct.observationMarkers', markers) }
    def plan = JsonOutput.toJson(spec.plan)
    def definitions = spec.checks ?: [[id: spec.checkId, plan: spec.plan]]
    def file = props.getProperty('octopus.connectionsFile')
    def recorder = new io.yuan.octopus.verification.ExecutionEvidence(vars.getObject('oct.context') ?: [:], spec.sensitiveContextKeys, [:])
    def destination = props.getProperty('octopus.requestEvidenceFile')
    def policy = io.yuan.octopus.verification.ExecutionEvidence.Policy.from(props)
    def attempts = []
    def attemptCount = 0
    def observer = { attempt ->
        attemptCount++
        attempt.query.checkIds = definitions.collect { it.id }
        if (attempts.size() < 500) {
            try { attempts.add(recorder.datastoreAttempt(destination, policy, attempt)) }
            catch (Exception ignored) { attempts.add([status:'CAPTURE_ERROR', resultPresent:false]) }
        }
    } as java.util.function.Consumer
    def sharedRead = spec.plan.kind in ['SQL','REDIS']
    def result = spec.capture ? runtime.capture(plan, file, spec.connectionKey, markers, spec.markerKey)
        : sharedRead ? runtime.verifyBatch(JsonOutput.toJson(definitions.collect { it.plan }), file, spec.connectionKey, vars.getObject('oct.context'), observer)
        : runtime.verify(plan, file, spec.connectionKey, vars.getObject('oct.context'), markers, spec.markerKey, observer)
    SampleResult.setSuccessful(result.success())
    SampleResult.setResponseCode(result.code())
    SampleResult.setResponseMessage(result.message())
    if (!spec.capture) {
        try {
            def outcomes = sharedRead ? result.outcomes() : [result]
            def checks = definitions.withIndex().collect { definition, index ->
            def outcome = outcomes[index]
            def selected = definition.plan
            def observation = outcome.observation()
            def check = [id: definition.id, kind: selected.kind, path: selected.expect.path,
                         expected: observation?.expected(), actual: observation?.actual(), actualPresent: observation?.actualPresent() ?: false,
                         result: outcome.success() ? 'PASS' : outcome.code() == 'VERIFY_MISMATCH' ? 'FAIL' : 'ERROR',
                         observationAttempt: attemptCount,
                         detail: selected.description + ' · ' + outcome.message()]
            if(selected.expect.value?.source == 'response') {
                def output = spec.responseOutputs?.find { it.key == selected.expect.value.value }
                check.expectedSource = 'API_RESPONSE'
                check.expectedPath = output?.path
                check.expectedContextKey = selected.expect.value.value
                check.detail += ' · API ' + (output?.path ?: selected.expect.value.value) + ' ↔ ' + selected.expect.path
            }
            check
            }
            def captured = [checks: recorder.checks(destination, policy, checks)]
            if (sharedRead) captured.datastore = [attemptCount:attemptCount, omittedAttempts:attemptCount-attempts.size(), attempts:attempts, checkIds:definitions.collect { it.id }]
            recorder.write(destination, SampleResult.getSampleLabel(), SampleResult.getStartTime(), ctx.getThread().getThreadName(), captured)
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
