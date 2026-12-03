import groovy.json.JsonSlurper
import io.yuan.octopus.verification.ExecutionEvidence

def destination = props.getProperty('octopus.requestEvidenceFile')
if (!destination) return
try {
    def spec = new JsonSlurper().parseText(new String(Base64.decoder.decode(Parameters), 'UTF-8'))
    def recorder = new ExecutionEvidence(vars.getObject('oct.context') ?: [:], spec.sensitiveContextKeys, spec.secretEnvironmentNames)
    vars.putObject('oct.evidence.recorder', recorder)
    def responseBody = prev.getResponseDataAsString()
    // Remember explicitly sensitive outputs before saving their response or assertion values.
    try {
        def document = new JsonSlurper().parseText(responseBody)
        (spec.sensitiveResponsePaths ?: []).each { path ->
            def value = document
            if (path.startsWith('$.body') && !(document instanceof Map && document.containsKey('body'))) path = '$' + path.substring(6)
            def matcher = (path.substring(1) =~ /\.([A-Za-z_][A-Za-z0-9_]*)|\[([0-9]+)\]/)
            while (matcher.find()) value = matcher.group(1) != null ? value[matcher.group(1)] : value[Integer.parseInt(matcher.group(2))]
            recorder.remember(value)
        }
    } catch (Exception ignored) { }
    def policy = ExecutionEvidence.Policy.from(props)
    def rawHeaders = prev.getRequestHeaders() ?: ''
    int requestMasks = recorder.masks()
    def headers = recorder.headers(rawHeaders)
    boolean cookieMasked = prev.getCookies() && !rawHeaders.toLowerCase(Locale.ROOT).contains('cookie:')
    if (cookieMasked) headers += '\nCookie: [REDACTED]'
    def rawBody = spec.hasBody ? (prev.getQueryString() ?: '') : ''
    def url = recorder.url(prev.getURL()?.toExternalForm())
    // Parse, redact, then truncate within the configured size, type and run budget.
    def requestBody = recorder.capture(destination, policy, rawBody, null, ExecutionEvidence.header(rawHeaders, 'Content-Type'), false, true)
    def request = [method: prev.getHTTPMethod(), url: url, headers: headers, body: requestBody.body,
                   contentType: requestBody.contentType, bodyBytes: requestBody.bodyBytes, sha256: requestBody.sha256,
                   redacted: recorder.masks() > requestMasks || cookieMasked, truncated: requestBody.truncated,
                   captureStatus: rawHeaders ? requestBody.captureStatus : 'UNAVAILABLE']
    int responseMasks = recorder.masks()
    boolean binary = prev.getDataType() == 'bin'
    def responseHeaders = recorder.headers(prev.getResponseHeaders())
    def responseBodyEvidence = recorder.capture(destination, policy, binary ? null : responseBody, prev.getResponseData(), prev.getContentType(), binary, false)
    def response = [status: prev.getResponseCode(), headers: responseHeaders, body: responseBodyEvidence.body,
                    bodyEncoding: responseBodyEvidence.bodyEncoding, contentType: prev.getContentType(),
                    bodyBytes: responseBodyEvidence.bodyBytes, sha256: responseBodyEvidence.sha256,
                    redacted: recorder.masks() > responseMasks, truncated: responseBodyEvidence.truncated,
                    captureStatus: prev.getResponseCode() ==~ /[1-5][0-9]{2}/ ? responseBodyEvidence.captureStatus : 'UNAVAILABLE']
    recorder.write(destination, prev.getSampleLabel(), prev.getStartTime(), prev.getThreadName(), [request: request, response: response])
} catch (Exception | LinkageError ignored) { }
