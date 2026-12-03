import type { Profile, Scenario } from '../../api/businessTesting';
import { refOf, scenarioIR } from './workbenchModel.ts';

export interface ExecutionTarget { key: string; label: string; service: string; api: string }
export interface ExecutionTargetGroup { keys: string[]; service: string; apis: string[] }

export function executionTargets(scenario: Scenario): ExecutionTarget[] {
  const ir = scenarioIR(scenario);
  const calls = [...ir.steps, ...(ir.cleanup || []).map(c => c.call)];
  if (!ir.executionSteps) return [...new Map(ir.operations.map(o => {
    const key = `${o.system}.${o.service}`;
    return [key, { key, label: `${o.system} / ${o.service}`, service: `${o.system} / ${o.service}`, api: '' }];
  })).values()];
  return calls.map((call, index) => {
    const operation = ir.operations.find(o => refOf(o) === call.operationRef);
    const api = operation ? `${operation.method} ${operation.path}` : call.label || `调用 ${index + 1}`;
    return { key: `call:${call.id}`, label: `${index + 1}. ${api}`, service: operation ? `${operation.system} / ${operation.service}` : api, api };
  });
}

/** Group only confirmed identical destinations. Keep unresolved or different targets independent. */
export function executionTargetGroups(scenario: Scenario, services: Profile['services']): ExecutionTargetGroup[] {
  const groups = new Map<string, ExecutionTargetGroup>();
  for (const target of executionTargets(scenario)) {
    const url = services[target.key]?.baseUrl;
    const identity = JSON.stringify([target.service, url || target.key]);
    const group = groups.get(identity) || { keys: [], service: target.service, apis: [] };
    group.keys.push(target.key);
    if (target.api && !group.apis.includes(target.api)) group.apis.push(target.api);
    groups.set(identity, group);
  }
  return [...groups.values()];
}

export function setExecutionTarget(profile: Profile, keys: string[], baseUrl: string): Profile {
  return { ...profile, services: { ...profile.services, ...Object.fromEntries(keys.map(key => [key, { baseUrl }])) } };
}

export function readableExecutionError(text: string, scenario: Scenario): string {
  return executionTargets(scenario).sort((a,b) => b.key.length - a.key.length).reduce((message, target) => {
    const callId = target.key.startsWith('call:') ? target.key.slice(5) : target.key;
    return message.replaceAll(target.key, target.label).replaceAll(callId, target.label);
  }, text);
}
