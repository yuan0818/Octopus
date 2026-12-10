import type { VerificationPlan, VerificationObservation } from '../../api/verification';
import { expectationLabels } from './verificationModel.ts';

export type VerificationCheck = { kind: string; expected: unknown; id?: string; path?: string | null };
export type ResponsePlan = { reads: (Pick<VerificationPlan, 'kind' | 'connection' | 'sql' | 'redis'> & { id: string })[];
  expected: unknown; arrays: { path: string; keys: string[]; ordered: boolean }[];
  times: { path: string; kind: string; precision?: string; zone?: string | null }[];
  nullEquivalences?: { path: string; reason: string }[] | null } & VerificationObservation;
export const isDatastoreCheck = (kind: string) => kind === 'DATASTORE_VERIFY' || kind === 'DATASTORE_RESPONSE';
const object = (value: unknown) => value !== null && typeof value === 'object' && !Array.isArray(value);
const displayValue = (value: unknown) => value === null ? '空值' : JSON.stringify(value) ?? '未设置';
export function observationLabel(value: unknown): string {
  if (!object(value)) return '';
  const plan = value as VerificationObservation;
  if (plan.kind === 'KAFKA') return `等待本次接口产生的新消息，最多 ${plan.timeoutMillis / 1000} 秒。`;
  return plan.retry ? `等待异步数据同步：最多 ${plan.retry.maxAttempts} 轮（含首次），间隔 ${plan.retry.intervalMillis} 毫秒，总等待上限 ${plan.timeoutMillis / 1000} 秒。原因：${plan.retry.reason || '待填写'}` : '单轮读取并比较，发现差异立即报告。';
}

/** Business intent only. This is a description of the configured check, never a coverage or pass verdict. */
export function verificationSummary(check: VerificationCheck): { title: string; expectation: string; scope: string; rules: string[] } | null {
  if (!isDatastoreCheck(check.kind)) return null;
  const invalid = { title: '数据检查待完善', expectation: '验证配置不完整，请查看技术详情或重新生成。', scope: '', rules: [] };
  if (!object(check.expected)) return invalid;
  if (check.kind === 'DATASTORE_RESPONSE') {
    const plan = check.expected as ResponsePlan;
    if (!Array.isArray(plan.reads) || !plan.reads.length || !Array.isArray(plan.arrays) || !Array.isArray(plan.times)) return invalid;
    const stores = [...new Set(plan.reads.map(r => r.kind === 'SQL' ? '数据库' : r.kind === 'REDIS' ? '缓存' : '存储'))].join('、');
    return { title: `接口与${stores}完整内容一致`, expectation: `接口返回的全部内容应与${stores}对应数据一致。`,
      scope: '检查嵌套对象、列表、空值，以及字段或记录的遗漏与多出。',
      rules: [...plan.arrays.map(a => `${a.path}：${a.ordered ? '检查列表顺序' : `按 ${a.keys.join('、')} 匹配，允许顺序不同`}`),
        ...plan.times.map(t => `${t.path}：${t.kind === 'local_datetime' ? '按本地日期时间比较' : t.kind === 'instant' ? '按同一时刻比较' : t.kind === 'date' ? '按日期比较' : '按时间比较'}${t.zone ? `，时区 ${t.zone}` : ''}`),
        ...(plan.nullEquivalences || []).map(r => `${r.path}：允许字段缺失与 null 等价；依据：${r.reason}`)] };
  }
  const plan = check.expected as VerificationPlan;
  if (!plan.expect || !['SQL', 'REDIS', 'KAFKA'].includes(plan.kind)) return invalid;
  const expected = plan.expect.value;
  const field = plan.expect.path?.replace(/^\$\.rows\[0\]\./, '').replace(/^\$\.value\.?/, '') || '内容';
  const store = plan.kind === 'SQL' ? '数据库' : plan.kind === 'REDIS' ? '缓存' : '消息';
  if (expected?.source === 'response') return { title: `接口与${store}字段一致`, expectation: `接口返回的对应字段应与${store}中的 ${field} 一致。`, scope: '仅核对所配置字段。', rules: [] };
  const comparison = `${expectationLabels[plan.expect.operator] || plan.expect.operator}${expected ? ` ${expected.source === 'context' ? `流程数据「${String(expected.value)}」` : displayValue(expected.value)}` : ''}`;
  if (plan.redis?.command === 'TTL') return { title: '缓存有效期', expectation: `缓存剩余有效期应${comparison} 秒。`, scope: '未设置过期时间为 -1，缓存不存在为 -2。', rules: [] };
  if (plan.redis?.command === 'EXISTS' && expected?.source === 'literal' && typeof expected.value === 'boolean') {
    const exists = plan.expect.operator === 'NE' ? !expected.value : expected.value;
    return { title: '缓存是否存在', expectation: exists ? '本次业务对应的缓存应存在。' : '本次业务对应的缓存应不存在。', scope: '此项只检查存在性。', rules: [] };
  }
  const quantity = plan.sql?.count ? '匹配记录数' : plan.sql && plan.expect.path === '$.rowCount' ? '查询返回行数' : null;
  return { title: quantity ? '数据库记录数量' : `${store}业务检查`, expectation: `${quantity || `${field} 字段`}应${comparison}。`, scope: quantity ? '数量检查不代表返回内容一致。' : '', rules: [] };
}

export const verificationResultLabel = (result: string) => ({ PASS: '通过', FAIL: '失败', ERROR: '无法判定', INCONCLUSIVE: '无法判定', NOT_RUN: '未执行', UNKNOWN: '结果未知' }[result] || result);
export const differenceLabel = (reason?: string) => {
  const code = reason?.split(' · ')[0] || '';
  return ({ VALUE_MISMATCH: '字段值或类型不同', NULL_MISMATCH: '空值不一致', MISSING_FIELD: '接口缺少字段', EXTRA_FIELD: '接口多出字段',
    DUPLICATE_IDENTITY: '列表身份重复', MISSING_IDENTITY: '列表项缺少身份字段', MISSING_ITEM: '接口缺少列表项', EXTRA_ITEM: '接口多出列表项', ORDER_MISMATCH: '列表顺序不同',
    INVALID_JSON: '响应不是有效 JSON', ROW_CARDINALITY: '查询记录数不符合约束', TIME_MISMATCH: '时间不同', TIME_FORMAT: '时间格式不符合约定', TIME_PRECISION: '时间精度不符合约定' } as Record<string,string>)[code] || reason || '值不一致';
};

export function checkValue(value: unknown, present = true, limited?: string | null) {
  if (!present) return '未取得值（缺失或未观察到）';
  if (limited && value === null) return '未采集或空值（证据采集受限）';
  return value === null ? '空值（null）' : JSON.stringify(value, null, 2) ?? '未取得值';
}
export const expectedPresent = (check: { expectedPresent?: boolean | null; detail?: string }) =>
  check.expectedPresent ?? !/(?:^|[ ·])expectedPresent=false(?:[ ·]|$)/.test(check.detail || '');
