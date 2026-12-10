import { Alert, Tag, Typography } from "antd";
import { formatHttpBody } from "./runReportModel";
import type { DatastoreTrace } from "./DatastoreQueryEvidence";

export type HttpRequestEvidence = {
  method?: string;
  url?: string;
  headers?: string;
  body?: string | null;
  bodyBytes?: number;
  contentType?: string | null;
  sha256?: string | null;
  redacted?: boolean;
  truncated?: boolean;
  captureStatus: "CAPTURED" | "UNAVAILABLE" | "TYPE_EXCLUDED" | "RUN_BUDGET_EXCEEDED";
};

export type ExecutionSample = {
  label: string;
  success: boolean;
  responseCode: string;
  elapsed: number;
  failure?: string;
  request?: HttpRequestEvidence;
  response?: HttpRequestEvidence & { status: string; bodyEncoding?: string; contentType?: string };
  checks?: CheckEvidence[];
  datastore?: DatastoreTrace;
};

export type CheckEvidence = { id: string; kind: string; path?: string; expected: unknown; actual: unknown; actualPresent: boolean; expectedPresent?: boolean | null; result: string; detail?: string; expectedSource?: string; expectedPath?: string; expectedContextKey?: string; observationAttempt?: number; valueCapture?: "TRUNCATED" | "RUN_BUDGET_EXCEEDED" | null };

/** Explains why a captured body is partial or absent; the size and checksum always describe the original body. */
export function CaptureNotice({ evidence, subject }: { evidence: HttpRequestEvidence; subject: "请求体" | "响应体" | "查询" | "查询结果" }) {
  const size = evidence.bodyBytes ? `原始大小 ${evidence.bodyBytes} 字节` : "";
  const digest = evidence.sha256 ? `，SHA-256 ${evidence.sha256.slice(0, 16)}…` : "";
  if (evidence.captureStatus === "TYPE_EXCLUDED") return <Alert type="info" showIcon message={`${subject}的内容类型（${evidence.contentType || "未知"}）不在采集范围内，只保留${size}${digest}。`} />;
  if (evidence.captureStatus === "RUN_BUDGET_EXCEEDED") return <Alert type="warning" showIcon message={`本次运行的证据总量已达上限，${subject}未保存；${size}${digest}。`} />;
  if (evidence.truncated) return <Alert type="warning" showIcon message={`${subject}超过单项采集上限，已在脱敏后截断；${size}${digest}。`} />;
  return null;
}

export default function RequestEvidence({ request }: { request?: HttpRequestEvidence }) {
  if (!request) return <Alert type="info" showIcon message="这次运行未保存实际请求，请重新运行后查看。" />;
  const text = `${request.method || ""} ${request.url || ""}\n${request.headers || ""}\n\n${request.body || ""}`;
  return <section className="bt-request-evidence" aria-label="实际请求详情">
    {request.captureStatus === "UNAVAILABLE" && <Alert type="warning" showIcon message="未取得完整请求记录，可能在连接建立前已失败。" />}
    <div className="bt-request-heading">
      <strong>本次实际请求</strong>
      {request.redacted && <Tag>敏感值已脱敏</Tag>}
      {request.url && <Typography.Text copyable={{ text }}>复制请求文本</Typography.Text>}
    </div>
    <h4>请求方法与完整 URL</h4>
    <pre>{request.method} {request.url || "未采集"}</pre>
    <h4>请求头</h4>
    <pre>{request.headers || "未采集"}</pre>
    <h4>请求体{request.bodyBytes ? ` · ${request.bodyBytes} 字节` : ""}</h4>
    <CaptureNotice evidence={request} subject="请求体" />
    {request.body ? <pre>{formatHttpBody(request)}</pre> : <p className="bt-muted">{request.captureStatus === "CAPTURED" && !request.bodyBytes ? "无请求体" : "未采集"}</p>}
  </section>;
}
