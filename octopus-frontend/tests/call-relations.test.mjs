import test from 'node:test';
import assert from 'node:assert/strict';
import { methodKey, relatedApis, relationGraph } from '../src/pages/Query/callRelationsModel.ts';

const method = (name, param = '') => ({qualifiedClassName:'example.Service',methodName:name,signature:`example.Service.${name}(${param})`,parameterTypes:param ? [param] : []});
const a = method('entry'), b = method('parent'), root = method('target'), c = method('child'), d = method('leaf');
const path = (direction, methods) => ({direction,steps:methods.map((m,i) => ({method:m,callType:i ? 'DIRECT' : 'ROOT',lineNumber:i * 10}))});
const data = {anchor:root,upstreamPaths:[path('UPSTREAM',[a,b,root])],downstreamPaths:[path('DOWNSTREAM',[root,c,d])],affectedPaths:[],truncated:false};
test('initial graph shows direct neighbors with correct caller-to-callee direction', () => {
  const graph = relationGraph(data,false,false);
  assert.deepEqual(graph.nodes.map(n=>n.id),[root,b,c].map(methodKey));
  assert.deepEqual(graph.edges.map(e=>[e.source,e.target]),[[b,root],[root,c]].map(pair=>pair.map(methodKey)));
  assert.ok(graph.nodes.find(n=>n.id===methodKey(b)).position.x < 0);
  assert.ok(graph.nodes.find(n=>n.id===methodKey(c)).position.x > 0);
});
test('expanding a direction reveals real intermediate edges without inventing shortcuts', () => {
  const graph = relationGraph(data,true,false);
  assert.ok(graph.edges.some(e=>e.source===methodKey(a) && e.target===methodKey(b)));
  assert.ok(!graph.edges.some(e=>e.source===methodKey(a) && e.target===methodKey(root)));
  assert.ok(!graph.nodes.some(n=>n.id===methodKey(d)));
  assert.equal(relationGraph(data,true,true).nodes.length,5);
});
test('shared paths deduplicate nodes and edges while overloads retain their identity', () => {
  const overloaded = method('child','String');
  const graph = relationGraph({...data,downstreamPaths:[...data.downstreamPaths,...data.downstreamPaths,path('DOWNSTREAM',[root,overloaded])]},true,true);
  assert.equal(graph.nodes.length,6); assert.equal(graph.edges.length,5);
  assert.notEqual(methodKey(c),methodKey(overloaded));
});
test('a method with no relationships still renders the anchor', () => {
  const graph=relationGraph({...data,upstreamPaths:[],downstreamPaths:[]},true,true);
  assert.equal(graph.nodes.length,1); assert.equal(graph.edges.length,0);
  assert.deepEqual(graph.nodes[0].position,{x:0,y:0});
});
test('associated APIs match actual upstream signatures, excluding downstream methods and other overloads', () => {
  const catalog=[a,c,method('entry','String')].map(m=>({signature:methodKey(m)}));
  assert.deepEqual(relatedApis(data,catalog),[catalog[0]]);
  const spaced={signature:'example.Service.entry( )'};
  assert.deepEqual(relatedApis(data,[spaced]),[spaced]);
});
