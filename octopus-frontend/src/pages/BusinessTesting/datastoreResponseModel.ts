import type { VerificationPlan } from '../../api/verification';
import { verificationValues } from './verificationModel.ts';
type Plan = {reads: Pick<VerificationPlan,'sql'|'redis'>[]};
export function datastoreValues(a: {kind:string;expected:unknown}) {
  if(a.kind !== 'DATASTORE_RESPONSE') return verificationValues(a.expected as VerificationPlan);
  return ((a.expected as Plan)?.reads || []).flatMap(r=>r.sql?.where.flatMap(f=>f.value?[f.value]:[]) || (r.redis?[r.redis.key]:[]));
}
