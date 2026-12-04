import test from 'node:test';
import assert from 'node:assert/strict';
import { requestContract, responseContract, schemaRows, operationDocument } from '../src/pages/AgentWorkspace/apiDocumentationModel.ts';

test('headers expose necessity, defaults, length, format and type constraints', () => {
  const operation={inputs:{
    'header.X-Token':{location:'header',name:'X-Token',type:'string',required:true},
    'query.limit':{location:'query',name:'limit',type:'integer',required:false},
  },requestSchema:{'x-octopus-parameters':{
    'header.X-Token':{type:'string',minLength:3,maxLength:20,pattern:'^[a-z]+$'},
    'query.limit':{type:'integer',format:'int32',minimum:0,maximum:50,default:0},
  }}};
  const result=requestContract(operation);
  assert.equal(result.groups.header[0].name,'X-Token');
  assert.equal(result.groups.header[0].necessity,'必填');
  assert.equal(result.groups.header[0].bounds,'长度 ≥ 3；长度 ≤ 20');
  assert.deepEqual(result.groups.header[0].rules,['正则：^[a-z]+$']);
  assert.equal(result.groups.query[0].type,'integer (int32)');
  assert.equal(result.groups.query[0].defaultValue,'0');
  assert.equal(result.groups.query[0].necessity,'可选');
});
test('body requiredness is separate from required fields and nested array elements retain their constraints', () => {
  const operation={inputs:{'body.items':{location:'body',name:'items',type:'array',required:false}},requestSchema:{
    type:'object','x-octopus-request-body-required':false,required:['items'],properties:{items:{type:'array',minItems:1,maxItems:3,
      items:{type:'object',required:['code'],properties:{code:{type:'string',maxLength:10},active:{type:'boolean',default:false}}}}},
  }};
  const request=requestContract(operation,{requestBody:{required:false,content:{'application/json':{}}}});
  assert.equal(request.bodyRequired,false);
  assert.equal(request.groups.header[0].name,'Content-Type');
  assert.equal(request.groups.header[0].necessity,'有 Body 时必填');
  assert.equal(request.bodyRows.find(r=>r.name==='$.items').necessity,'父对象存在时必填');
  assert.equal(request.bodyRows.find(r=>r.name==='$.items').bounds,'元素数 ≥ 1；元素数 ≤ 3');
  assert.equal(request.bodyRows.find(r=>r.name==='$.items[].code').bounds,'长度 ≤ 10');
  assert.equal(request.bodyRows.find(r=>r.name==='$.items[].active').defaultValue,'false');
});
test('unresolved header names remain visible and an explicit Content-Type header is not duplicated', () => {
  const request=requestContract({inputs:{header:{location:'header',name:'content-type',type:'string',required:false}},requestSchema:{
    'x-octopus-unresolved-parameters':[{location:'header',nameExpression:'${app.header:X-Token}',required:true,schema:{type:'string'}}],
  }},{requestBody:{required:true,content:{'application/json':{}}}});
  assert.equal(request.groups.header.length,2);
  assert.equal(request.groups.header[1].name,'${app.header:X-Token}');
  assert.equal(request.groups.header[1].necessity,'必填');
  assert.match(request.groups.header[1].description,/配置表达式/);
  assert.equal(request.groups.header[0].bounds,'未声明');
});
test('each error status presents its own response fields, fixed values, variants and handler conditions', () => {
  const responses={
    400:{type:'object',properties:{code:{type:'integer',const:400},message:{type:'string',maxLength:200}},
      'x-octopus-response-condition':'参数校验异常进入此处理器时','x-octopus-response-exceptions':['ValidationException']},
    404:{type:'object',properties:{resourceId:{type:'integer',format:'int64'},error:{type:'string',enum:['NOT_FOUND']}}},
  };
  const bad=responseContract(responses[400]),missing=responseContract(responses[404]);
  assert.deepEqual(bad.rows.map(r=>r.name),['$','$.code','$.message']);
  assert.equal(bad.rows[1].rules[0],'固定值：400');
  assert.equal(bad.condition,'参数校验异常进入此处理器时');
  assert.deepEqual(bad.exceptions,['ValidationException']);
  assert.deepEqual(missing.rows.map(r=>r.name),['$','$.resourceId','$.error']);
  assert.equal(missing.rows[2].rules[0],'枚举："NOT_FOUND"');
  assert.equal(responseContract({type:'null'}).noBody,true);
  assert.equal(responseContract({'x-octopus-response-variants':[responses[400],responses[404]]}).variants.length,2);
});
test('unknown lengths and conditional validation are displayed without inventing universal limits', () => {
  const rows=schemaRows({type:'object',properties:{name:{type:'string'},grouped:{type:'string',
    'x-octopus-validation-annotations':['@Size(min=10, groups=Strict.class)']}}},'request',true);
  assert.equal(rows[1].bounds,'未声明');
  assert.equal(rows[2].bounds,'见校验声明');
  assert.match(rows[2].rules.join(' '),/对应校验组/);
});
test('document lookup includes service and HTTP method so same paths never share the wrong response', () => {
  const document={documents:{
    'app/a':{openApi:{paths:{'/same':{get:{responses:{200:{}}},post:{responses:{201:{}}}}}}},
    'app/b':{openApi:{paths:{'/same':{get:{responses:{404:{}}}}}}},
  }};
  assert.deepEqual(Object.keys(operationDocument(document,{system:'app',service:'a',path:'/same',method:'POST'}).responses),['201']);
  assert.deepEqual(Object.keys(operationDocument(document,{system:'app',service:'b',path:'/same',method:'GET'}).responses),['404']);
});
