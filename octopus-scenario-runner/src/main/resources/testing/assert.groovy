import groovy.json.JsonSlurper
import groovy.json.JsonOutput

def spec = new JsonSlurper().parseText(new String(Base64.decoder.decode(Parameters), 'UTF-8'))
def step = spec.step
step.assertions = step.assertions.findAll { it.kind != 'DATASTORE_VERIFY' }
def errors = []
def schemaDetails = []
def checks = []
def typeMatches = { value, type ->
    switch(type) {
        case 'string': return value instanceof String
        case 'boolean': return value instanceof Boolean
        case 'number': return value instanceof Number
        case 'integer': return value instanceof Number && value.toBigDecimal().stripTrailingZeros().scale() <= 0
        case 'object': return value instanceof Map
        case 'array': return value instanceof List
        default: return false
    }
}
def document = null
boolean decoded = true
if(step.outputs || step.states || step.assertions.any { it.kind != 'STATUS_EQUALS' }) {
    try { document = new JsonSlurper().parseText(prev.getResponseDataAsString()) }
    catch (Exception ignored) { decoded = false }
}
def select = { path ->
    if (!decoded) throw new IllegalStateException('响应体不是有效 JSON')
    def value = document
    if(path ==~ /\$\.body(?:[.\[].*)?/ && !(document instanceof Map && document.containsKey('body'))) path = '$' + path.substring('$.body'.length())
    def matcher = (path.substring(1) =~ /\.([A-Za-z_][A-Za-z0-9_]*)|\[([0-9]+)\]/)
    while(matcher.find()) {
        if(matcher.group(1) != null) {
            def key = matcher.group(1)
            if(!(value instanceof Map) || !value.containsKey(key)) throw new IllegalStateException('响应字段不存在')
            value = value[key]
        } else {
            int index = Integer.parseInt(matcher.group(2))
            if(!(value instanceof List) || index >= value.size()) throw new IllegalStateException('响应数组下标不存在')
            value = value[index]
        }
    }
    value
}
def oracleContext = vars.getObject('oct.context')
step.assertions.each { assertion ->
    def check = [id: assertion.id, kind: assertion.kind, path: assertion.path,
                 expected: assertion.kind == 'SCHEMA_CONFORMS' ? spec.responseSchemas[assertion.id] : assertion.kind == 'JSON_EXISTS' ? '字段存在（允许 null）' : assertion.expected,
                 actual: null, actualPresent: false, result: 'PASS', detail: '']
    try {
        check.actual = assertion.kind == 'STATUS_EQUALS' ? prev.getResponseCode() : select(assertion.path)
        check.actualPresent = true
        switch(assertion.kind) {
            case 'STATUS_EQUALS': if(check.actual != String.valueOf(assertion.expected.intValue())) check.result = 'FAIL'; break
            case 'JSON_EQUALS': if(check.actual != assertion.expected) check.result = 'FAIL'; break
            case 'JSON_EXISTS': break
            case 'JSON_EQUALS_CONTEXT':
            case 'JSON_CONTAINS_CONTEXT':
                def reference = assertion.expected
                if(!(reference instanceof Map) || !oracleContext.containsKey(reference.key)) throw new IllegalStateException('断言上下文不可用')
                check.expected = oracleContext[reference.key]
                if(assertion.kind == 'JSON_EQUALS_CONTEXT') {
                    if(check.actual != check.expected) check.result = 'FAIL'
                } else if(!(check.actual instanceof List) || !check.actual.any { item ->
                    reference.field ? item instanceof Map && item.containsKey(reference.field) && item[reference.field] == check.expected : item == check.expected
                }) check.result = 'FAIL'
                break
            case 'SCHEMA_CONFORMS':
                def problems = Class.forName('io.yuan.octopus.verification.JsonSchemaSubset').violations(check.expected, check.actual)
                if(problems) {
                    check.result = 'FAIL'; check.detail = problems.join('; ')
                    schemaDetails.addAll(problems.take(5).collect { assertion.id + ' ' + it })
                }
                break
            default: check.result = 'ERROR'; check.detail = '不支持的检查类型'
        }
        if(check.result == 'FAIL' && !check.detail) check.detail = '实际值与预期不一致'
    } catch(Exception ignored) {
        check.result = 'FAIL'; check.detail = decoded ? '检查字段不存在或无法完成检查' : '响应体不是有效 JSON'
    }
    if(check.result != 'PASS') errors.add(assertion.id)
    checks.add(check)
}
def context = vars.getObject('oct.context')
if (context == null) { context = [:]; vars.putObject('oct.context', context) }
def pending = [:]
step.outputs.each { output ->
    def check = [id: 'output:' + output.key, kind: 'OUTPUT', path: output.path,
                 expected: [type: output.type, contextKey: output.key], actual: null, actualPresent: false,
                 sensitive: output.sensitive, result: 'PASS', detail: '']
    try {
        check.actual = select(output.path); check.actualPresent = true
        if(!typeMatches(check.actual, output.type) || context.containsKey(output.key)) {
            check.result = 'FAIL'; check.detail = '提取值类型不符或上下文键已存在'
        } else pending[output.key] = check.actual
    } catch(Exception ignored) { check.result = 'FAIL'; check.detail = '无法从响应中提取字段' }
    if(check.result != 'PASS') errors.add(check.id)
    checks.add(check)
}
step.states.each { constraint ->
    def check = [id: 'state:' + constraint.ruleId, kind: 'STATE', path: constraint.afterPath, expected: null, actual: null, actualPresent: false, result: 'PASS', detail: '']
    try {
        def rule = spec.stateModels.find { it.modelId == constraint.modelId }.transitions.find { it.ruleId == constraint.ruleId }
        def negative = spec.negativeRule == constraint.modelId + '/' + constraint.ruleId
        check.expected = [entity: context[constraint.entityContext], state: negative ? context[constraint.observedContext] : rule.to]
        check.actual = [entity: select(constraint.afterEntityPath), state: select(constraint.afterPath)]; check.actualPresent = true
        if(check.actual != check.expected) { check.result = 'FAIL'; check.detail = '实体或业务状态与预期不一致' }
    } catch(Exception ignored) { check.result = 'FAIL'; check.detail = '业务状态检查无法完成' }
    if(check.result != 'PASS') errors.add(check.id)
    checks.add(check)
}
if(!errors) context.putAll(pending)
try {
    def recorder = vars.getObject('oct.evidence.recorder')
    def destination = props.getProperty('octopus.requestEvidenceFile')
    if(recorder != null) recorder.write(destination, prev.getSampleLabel(), prev.getStartTime(), prev.getThreadName(),
            [checks: recorder.checks(destination, io.yuan.octopus.verification.ExecutionEvidence.Policy.from(props), checks)])
} catch(Exception ignored) { }

// Phase 2.1：轮询。未通过且未到最后一轮时，本轮记为 POLL_RETRY（不提交上下文、不触发失败停止），等待下一轮。
boolean pollRetry = false
if(step.poll) {
    def key = 'oct.poll.' + step.id
    int attempt = Integer.parseInt(vars.get(key + '.attempt') ?: '0') + 1
    vars.put(key + '.attempt', String.valueOf(attempt))
    long interval = step.poll.intervalMillis.longValue()
    long timeout = step.poll.timeoutMillis.longValue()
    long started = Long.parseLong(vars.get(key + '.start') ?: String.valueOf(System.currentTimeMillis()))
    long maxAttempts = timeout.intdiv(interval) + 1
    // 最多 timeout/interval+1 轮；若请求本身很慢导致累计耗时已超过 timeout，也立即结束
    boolean last = attempt >= maxAttempts || System.currentTimeMillis() - started >= timeout
    if(errors && !last) {
        pollRetry = true
        vars.put(key + '.continue', 'true')
        vars.put(key + '.delay', String.valueOf(interval))
    } else {
        vars.put(key + '.continue', 'false')
        if(errors) errors.add('poll_timeout_after_' + attempt + '_attempts')
    }
}
// 用例生成探测（设计 8.3）：仅当 -Joctopus.probeEvidenceFile 存在时，写入断言路径上的实际值与输出值摘要。
// 正式运行不设置该属性，行为不变。文件位于 rwx------ 的运行目录，服务端脱敏后立即删除。
def probeEvidence = props.getProperty('octopus.probeEvidenceFile')
if(probeEvidence && !pollRetry) {
    try {
        def normalize = { v ->
            if(v == null) return 'null'
            if(v instanceof String) return v
            if(v instanceof Number) return new BigDecimal(v.toString()).stripTrailingZeros().toPlainString()
            if(v instanceof Boolean) return v.toString()
            return JsonOutput.toJson(v)
        }
        def sha = { v -> java.security.MessageDigest.getInstance('SHA-256').digest(normalize(v).getBytes('UTF-8')).encodeHex().toString() }
        def doc = null
        try { doc = new JsonSlurper().parseText(prev.getResponseDataAsString()) } catch(Exception ignored) { }
        def pick = { path ->
            def value = doc
            if(path ==~ /\$\.body(?:[.\[].*)?/ && !(doc instanceof Map && doc.containsKey('body'))) path = '$' + path.substring('$.body'.length())
            def m = (path.substring(1) =~ /\.([A-Za-z_][A-Za-z0-9_]*)|\[([0-9]+)\]/)
            while(m.find()) {
                if(m.group(1) != null) { if(!(value instanceof Map) || !value.containsKey(m.group(1))) return ['missing': true]; value = value[m.group(1)] }
                else { int i = Integer.parseInt(m.group(2)); if(!(value instanceof List) || i >= value.size()) return ['missing': true]; value = value[i] }
            }
            return ['value': value]
        }
        def rows = step.assertions.collect { a ->
            def row = ['id': a.id, 'path': a.path]
            if(a.kind == 'STATUS_EQUALS') row.actual = prev.getResponseCode()
            else if(a.path != null && doc != null) {
                def got = pick(a.path)
                if(got.missing) row.missing = true
                else { def text = got.value instanceof String ? got.value : JsonOutput.toJson(got.value); row.actual = text.length() > 2048 ? text.substring(0, 2048) : text }
            }
            row
        }
        def outs = step.outputs.collect { o ->
            def got = doc != null && o.path != null ? pick(o.path) : ['missing': true]
            got.missing ? ['key': o.key, 'missing': true, 'sensitive': o.sensitive] : ['key': o.key, 'sha256': sha(got.value), 'sensitive': o.sensitive]
        }
        def line = JsonOutput.toJson(['callId': step.id, 'status': prev.getResponseCode(), 'assertions': rows, 'outputs': outs])
        synchronized(probeEvidence.intern()) {
            new File(probeEvidence).withWriterAppend('UTF-8') { it.write(line + '\n') }
        }
    } catch(Exception ignored) { }
}
if(pollRetry) {
    AssertionResult.setFailure(false)
    prev.setResponseMessage('POLL_RETRY')
    prev.setSuccessful(true)
    return
}
if(errors) {
    AssertionResult.setFailure(true)
    AssertionResult.setFailureMessage('Business verification failed: ' + errors.unique().join(', ')
        + (schemaDetails ? ' | schema: ' + schemaDetails.join('; ') : ''))
    prev.setSuccessful(false)
} else {
    // A deliberately expected 4xx/5xx is successful only after every business oracle passes.
    AssertionResult.setFailure(false)
    prev.setSuccessful(true)
}

if (errors && vars.getObject('oct.flowRunState') != null) {
    synchronized(props) {
        if(vars.get('oct.isCleanup') != 'true') vars.getObject('oct.flowRunState').failed = true
    }
}

if(errors && vars.getObject('oct.flowRunState') != null && vars.get('oct.isCleanup') != 'true' && prev.getResponseCode() ==~ /[1-5][0-9]{2}/) { synchronized(props) {vars.getObject('oct.flowRunState').businessFailed=true} }
