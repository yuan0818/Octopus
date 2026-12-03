import axios from 'axios';
import type { FlowRevision, TestPoint, IntentDetail } from './businessTesting';
const http=axios.create({baseURL:'/business-testing/api/business-testing/cases',timeout:30000});
export interface CaseRun {id:string;state:string;verdict:string;flowRevision:number;createdAt:string}
export interface CaseSummary {stepCount:number;callCount:number;assertionCount:number;statusCodes:number[];checkKinds:string[];environmentKeys:string[];scope:string}
export interface CaseEntry {flowId:string;flowRevision:number;pointId:string;title:string;flowName:string;category:string;status:string;projects:string[];apis:string[];latestRun:CaseRun|null;summary:CaseSummary;hasExecutionVersion:boolean}
export interface CasePage {items:CaseEntry[];total:number;page:number;size:number;projects:string[];apis:string[]}
export interface CaseDetail {flow:FlowRevision;point:TestPoint;versions:{flowRevision:number;status:string;contentHash:string;confirmedAt:string|null}[];executions:{scenarioId:string;flowRevision:number;irHash:string;createdAt:string;latestRun:CaseRun|null}[];sources:NonNullable<IntentDetail['sources']>;warnings:string[]}
export interface CaseComparison {targetRevision:number;expectedHash:string;compatible:boolean;items:{intentId:string;action:'NEW'|'UPDATE'|'DUPLICATE'|'CONFLICT'|'REJECTED';pointId:string|null;title:string|null}[]}
export interface CaseAdopted {flow:FlowRevision;added:number;updated:number;skipped:number;pointIds:string[]}
export interface CaseSuggestion {taskId:string;flowId:string;flowRevision:number;flowName:string;state:string;pending:number;duplicates:number;createdAt:string}
export const caseLibrary={
 list:(params:Record<string,string|number>)=>http.get<CasePage>('',{params}).then(r=>r.data),
 detail:(flowId:string,pointId:string,revision?:number)=>http.get<CaseDetail>(`/${encodeURIComponent(flowId)}/${encodeURIComponent(pointId)}`,{params:{revision}}).then(r=>r.data),
 suggestions:()=>http.get<CaseSuggestion[]>('/suggestions').then(r=>r.data),
 compare:(taskId:string)=>http.get<CaseComparison>(`/suggestions/${taskId}/comparison`).then(r=>r.data),
 adopt:(taskId:string,body:{targetRevision:number;expectedHash:string;intentIds:string[];decisions:Record<string,string>})=>http.post<CaseAdopted>(`/suggestions/${taskId}/adopt`,body).then(r=>r.data),
};
