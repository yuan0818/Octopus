import type { ApiDocumentationSnapshot, Operation } from '../../api/businessTesting';

export const object = (value: unknown): Record<string, unknown> => value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {};
const strings = (value: unknown): string[] => Array.isArray(value) ? value.filter((v): v is string => typeof v === 'string') : [];
const literal = (value: unknown) => JSON.stringify(value) ?? String(value);
export interface ContractRow {
  name: string; necessity: string; type: string; bounds: string; rules: string[]; defaultValue: string; description: string; declarations: string[];
}
export function typeText(value: unknown): string {
  const schema = object(value);
  if (value === false) return '不允许任何值';
  const type = schema.type || (schema.properties ? 'object' : schema.items ? 'array' : undefined);
  const text = Array.isArray(type) ? type.join(' | ') : type === 'array' ? `array<${typeText(schema.items)}>` : typeof type === 'string' ? type
    : schema['x-octopus-unresolved'] ? '类型待解析' : schema.oneOf || schema.anyOf ? '多种结构' : '任意 JSON 值';
  return `${text}${schema.format ? ` (${schema.format})` : ''}`;
}
function row(name: string, schema: Record<string, unknown>, necessity: string, description = ''): ContractRow {
  const bounds: string[] = [];
  for (const [min, max, label] of [['minLength','maxLength','长度'],['minItems','maxItems','元素数'],['minProperties','maxProperties','字段数']]) {
    if (typeof schema[min] === 'number') bounds.push(`${label} ≥ ${schema[min]}`);
    if (typeof schema[max] === 'number') bounds.push(`${label} ≤ ${schema[max]}`);
  }
  for (const [key, operator] of [['minimum','≥'],['maximum','≤'],['exclusiveMinimum','>'],['exclusiveMaximum','<']])
    if (typeof schema[key] === 'number') bounds.push(`值 ${operator} ${schema[key]}`);
  const rules: string[] = [];
  if (Array.isArray(schema.enum)) rules.push(`枚举：${schema.enum.map(literal).join('、')}`);
  if (Object.hasOwn(schema,'const')) rules.push(`固定值：${literal(schema.const)}`);
  if (typeof schema.pattern === 'string') rules.push(`正则：${schema.pattern}`);
  if (typeof schema.multipleOf === 'number') rules.push(`步长：${schema.multipleOf}`);
  if (schema.uniqueItems === true) rules.push('元素不可重复');
  if (schema['x-octopus-non-blank'] === true) rules.push('不可为空白字符串');
  if (schema.nullable === true || Array.isArray(schema.type) && schema.type.includes('null')) rules.push('允许 null');
  if (schema.nullable === false) rules.push('不允许 null');
  if (schema['x-octopus-unresolved'] === true) rules.push('包含未解析声明，不能据此补造限制');
  const declarations = strings(schema['x-octopus-validation-annotations']);
  if (declarations.some(a => /\bgroups\s*=/.test(a))) rules.push('分组校验仅在对应校验组启用时适用');
  const legacyBounds = declarations.some(a => /@(Size|Length|Min|Max|DecimalMin|DecimalMax|NotEmpty|NotBlank)\b/.test(a));
  return {name, necessity, type:typeText(schema), bounds:bounds.join('；') || (legacyBounds ? '见校验声明' : '未声明'), rules,
    defaultValue:Object.hasOwn(schema,'default') ? literal(schema.default) : typeof schema['x-octopus-default-expression'] === 'string' ? `配置表达式：${schema['x-octopus-default-expression']}` : '未声明',
    description:[description, typeof schema.description === 'string' ? schema.description : '', schema['x-octopus-constraint-origin'] === 'RECORD_CONSTRUCTOR_GUARD' ? '构造器校验' : ''].filter(Boolean).join('；'), declarations};
}

/** Requiredness applies to the owning object; an optional parent does not make every child globally mandatory. */
export function schemaRows(value: unknown, mode: 'request' | 'response', bodyRequired?: boolean): ContractRow[] {
  const rows: ContractRow[] = [];
  const walk = (schema: Record<string, unknown>, path: string, necessity: string, conditional: boolean, depth: number) => {
    if (depth > 10) return;
    rows.push(row(path,schema,necessity));
    const required = strings(schema.required);
    for (const [name, child] of Object.entries(object(schema.properties))) {
      const isRequired = required.includes(name);
      const needed = isRequired ? conditional ? mode === 'response' ? '父对象存在时必返' : '父对象存在时必填' : mode === 'response' ? '必返' : '必填' : mode === 'response' ? '未声明必返' : '可选';
      walk(object(child),`${path}.${name}`,needed,conditional || !isRequired,depth+1);
    }
    if (schema.items) walk(object(schema.items),`${path}[]`,'每个元素',conditional,depth+1);
    if (schema.additionalProperties)
      walk(object(schema.additionalProperties),`${path}.*`,'可选',true,depth+1);
  };
  walk(object(value),'$',mode === 'response' ? '响应体' : bodyRequired === true ? '必填' : bodyRequired === false ? '可选' : '未声明',bodyRequired === false,0);
  return rows;
}

export function operationDocument(document: ApiDocumentationSnapshot, operation: Operation) {
  const openApi=object(document.documents[`${operation.system}/${operation.service}`]?.openApi);
  return object(object(object(openApi.paths)[operation.path])[operation.method.toLowerCase()]);
}
export function requestContract(operation: Operation, exported: Record<string, unknown> = {}) {
  const schema=object(operation.requestSchema), parameters=object(schema['x-octopus-parameters']);
  const groups: Record<string,ContractRow[]> = {header:[],path:[],query:[],cookie:[]};
  for (const [key,port] of Object.entries(operation.inputs)) {
    if (port.location === 'body') continue;
    (groups[port.location] ||= []).push(row(port.name,{type:port.type,...object(parameters[key])},port.required ? '必填' : '可选'));
  }
  if (Array.isArray(schema['x-octopus-unresolved-parameters'])) for (const value of schema['x-octopus-unresolved-parameters']) {
    const parameter=object(value), location=String(parameter.location || 'query');
    (groups[location] ||= []).push(row(String(parameter.nameExpression || parameter.name || '名称待解析'),object(parameter.schema),
      parameter.required === true ? '必填' : parameter.required === false ? '可选' : '未声明','参数名称由配置表达式决定'));
  }
  const body=object(exported.requestBody), mediaTypes=Object.keys(object(body.content));
  if (mediaTypes.length && !groups.header.some(r => r.name.toLowerCase() === 'content-type'))
    groups.header.unshift(row('Content-Type',{type:'string',enum:mediaTypes},'有 Body 时必填','请求体媒体类型'));
  const hasBody=Object.values(operation.inputs).some(p=>p.location==='body') || Object.hasOwn(schema,'x-octopus-request-body-required') || !!Object.keys(body).length;
  const bodyRequired=typeof schema['x-octopus-request-body-required'] === 'boolean' ? schema['x-octopus-request-body-required']
    : typeof body.required === 'boolean' ? body.required : undefined;
  return {groups, hasBody, bodyRequired, bodyRows:hasBody ? schemaRows(schema,'request',bodyRequired) : []};
}
export function responseContract(value: unknown) {
  const schema=object(value);
  const variants=Array.isArray(schema['x-octopus-response-variants']) ? schema['x-octopus-response-variants']
    : Array.isArray(schema.oneOf) ? schema.oneOf : Array.isArray(schema.anyOf) ? schema.anyOf : [];
  return {noBody:schema.type==='null', type:typeText(schema), condition:typeof schema['x-octopus-response-condition']==='string' ? schema['x-octopus-response-condition'] : '',
    exceptions:strings(schema['x-octopus-response-exceptions']), rows:schemaRows(schema,'response'), variants:variants.map(v=>schemaRows(v,'response'))};
}
