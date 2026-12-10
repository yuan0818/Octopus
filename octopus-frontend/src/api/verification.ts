import axios from "axios";
import type { Binding } from "./businessTesting";
const http = axios.create({ baseURL: "/business-testing/api/business-testing/verifications", timeout: 270000 });
export type VerificationValue = Binding | { source: "response"; value: string };
export type VerificationRetry = { maxAttempts: number; intervalMillis: number; reason: string };
export type VerificationObservation = { timeoutMillis: number; retry?: VerificationRetry | null; kind?: string };
export interface VerificationPlan {
  kind: "SQL" | "REDIS" | "KAFKA";
  connection: { repositoryKey: string; modulePath: string; connectionId: string };
  description: string;
  sql: { table: string; columns: string[]; count: boolean; where: { column: string; operator: string; value: Binding | null }[] } | null;
  redis: { command: string; keyPrefix: string; key: Binding; field: string | null } | null;
  kafka: { topic: string; key: Binding } | null;
  expect: { path: string; operator: string; value: VerificationValue | null };
  timeoutMillis: number;
  retry?: VerificationRetry | null;
}
export interface DatastoreSchemaSnapshot { capturedAt: string; digest: string; availableTables: string[]; tables: { name: string; ddl: string; ddlSource: string }[] }
export interface VerificationSuggestion { schema?: DatastoreSchemaSnapshot; plan: VerificationPlan | null; preview: string; questions: string[]; assumptions: string[]; model: string }
export const verificationApi = {
  schema: (source: VerificationPlan["connection"], environment: string, tables: string[] = []) => http.post<DatastoreSchemaSnapshot>("/schema", { source, environment, tables }).then(r => r.data),
  suggest: (body: { source: VerificationPlan["connection"]; environment: string; description: string; variables: Record<string,string>; responseVariables?: Record<string,string>; tables?: string[]; model: string }) =>
    http.post<VerificationSuggestion>("/suggest", body).then(r => r.data),
  preview: (plan: VerificationPlan, environment: string) => http.post<{ preview: string }>("/preview", { plan, environment }).then(r => r.data),
};
