import test from 'node:test';
import assert from 'node:assert/strict';
import { executionTargets, executionTargetGroups, setExecutionTarget, readableExecutionError } from '../src/pages/BusinessTesting/executionEnvironmentModel.ts';
import { executionProfile } from '../src/pages/BusinessTesting/workbenchModel.ts';

const operation = {operationId:'tasks',revision:'v1',system:'Octopus',service:'api',method:'GET',path:'/tasks'};
const call = id => ({id,operationRef:'tasks@v1',inputs:{}});
const scenario = {irJson:JSON.stringify({operations:[operation],steps:[call('first'),call('second')],cleanup:[{call:call('cleanup')}],initialContext:{},executionSteps:[{id:'step',callIds:['first','second']}]})};
test('identical service destinations share an editor while keeping all call keys and cleanup', () => {
  const profile=executionProfile(scenario);
  Object.values(profile.services).forEach(target=>target.baseUrl='http://api:8080');
  const groups=executionTargetGroups(scenario,profile.services);
  assert.deepEqual(groups,[{keys:['call:first','call:second','call:cleanup'],service:'Octopus / api',apis:['GET /tasks']}]);
  const updated=setExecutionTarget(profile,groups[0].keys,'http://another:8080');
  assert.ok(Object.values(updated.services).every(target=>target.baseUrl==='http://another:8080'));
  assert.ok(Object.values(profile.services).every(target=>target.baseUrl==='http://api:8080'));
  const single=setExecutionTarget(updated,['call:second'],'http://override:8080');
  assert.equal(single.services['call:first'].baseUrl,'http://another:8080');
  assert.equal(single.services['call:second'].baseUrl,'http://override:8080');
});
test('unresolved destinations, different URLs and distinct services are never merged', () => {
  const profile=executionProfile(scenario);
  assert.equal(executionTargetGroups(scenario,profile.services).length,3);
  profile.services['call:first'].baseUrl='http://api:8080';
  profile.services['call:second'].baseUrl='http://other:8080';
  assert.equal(executionTargetGroups(scenario,profile.services).length,3);
  const ir=JSON.parse(scenario.irJson);
  ir.operations.push({...operation,operationId:'admin',service:'admin'});
  ir.steps[1].operationRef='admin@v1';
  Object.values(profile.services).forEach(target=>target.baseUrl='http://api:8080');
  assert.equal(executionTargetGroups({irJson:JSON.stringify(ir)},profile.services).length,2);
});
test('labels and warnings identify the API and call order without exposing internal target IDs', () => {
  assert.deepEqual(executionTargets(scenario).map(t=>t.label),['1. GET /tasks','2. GET /tasks','3. GET /tasks']);
  assert.equal(readableExecutionError('first：未配置测试地址；填写 call:second 的完整 HTTP / HTTPS 测试地址',scenario),'1. GET /tasks：未配置测试地址；填写 2. GET /tasks 的完整 HTTP / HTTPS 测试地址');
});
test('legacy profiles retain their service keys', () => {
  const ir=JSON.parse(scenario.irJson);delete ir.executionSteps;
  ir.operations.push({...operation,operationId:'list'});
  assert.deepEqual(executionTargets({irJson:JSON.stringify(ir)}),[{key:'Octopus.api',label:'Octopus / api',service:'Octopus / api',api:''}]);
});
