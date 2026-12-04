type HttpBody = { body?: string | null; contentType?: string | null; headers?: string; bodyEncoding?: string };

export function formatHttpBody(evidence: HttpBody): string {
  const body = evidence.body || '';
  const contentType = evidence.contentType || evidence.headers?.match(/^content-type\s*:\s*([^\r\n]*)/im)?.[1] || '';
  const mediaType = contentType.split(';')[0].trim().toLowerCase();
  if (evidence.bodyEncoding === 'base64' || !(mediaType === 'application/json' || mediaType.endsWith('+json'))) return body;
  try { JSON.parse(body); } catch { return body; }

  // Change whitespace only: parsing and serializing would round large IDs and rewrite numeric evidence.
  const tokens = body.match(/"(?:\\.|[^"\\])*"|[^\s"{}[\],:]+|[{}[\],:]/g) || [];
  let depth = 0;
  const parts: string[] = [];
  for (let i = 0; i < tokens.length; i++) {
    const token = tokens[i];
    if (token === '{' || token === '[') {
      parts.push(token);
      depth++;
      // Avoid expanding unusually deep bodies into huge display strings.
      if (depth > 100) return body;
      if (tokens[i + 1] !== (token === '{' ? '}' : ']')) parts.push('\n', '  '.repeat(depth));
    } else if (token === '}' || token === ']') {
      depth--;
      if (tokens[i - 1] !== (token === '}' ? '{' : '[')) parts.push('\n', '  '.repeat(depth));
      parts.push(token);
    } else if (token === ',') {
      parts.push(',\n', '  '.repeat(depth));
    } else {
      parts.push(token === ':' ? ': ' : token);
    }
  }
  return parts.join('');
}
