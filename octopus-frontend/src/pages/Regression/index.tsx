import { useCallback, useEffect, useMemo, useState } from "react";
import { Link, useSearchParams } from "react-router-dom";
import { Alert, App, Button, Card, Col, Collapse, Descriptions, Row, Space, Statistic, Table, Tag, Typography } from "antd";
import { ReloadOutlined, StopOutlined } from "@ant-design/icons";
import { regressionApi, errorMessage, type BatchItem, type MetricsRow, type RegressionBatch } from "../../api/regression";
import PrecisionPreview from '../AgentWorkspace/PrecisionPreview';
import { palette } from '../../theme';

const verdictColor: Record<string, string> = {
  PASS: "green", FAIL: "red", INCONCLUSIVE: "orange", NO_AFFECTED_TESTS: "default", PENDING: "blue",
};
const verdictText: Record<string, string> = {
  PASS: "通过", FAIL: "失败", INCONCLUSIVE: "无法判定", NO_AFFECTED_TESTS: "无受影响测试", PENDING: "进行中",
};
const itemColor: Record<string, string> = { PENDING: "default", SUBMITTED: "blue", SKIPPED: "orange", ERROR: "red" };

function short(sha: string) { return sha ? sha.slice(0, 8) : ""; }

/**
 * Phase 1A / 1E：变更触发的批量回归与 LLM 建议度量。
 * 批次由 Agent、CI 或 Gerrit 变更审查发起；后台按全局并发上限逐个执行受影响的已确认测试点。
 */
export default function RegressionPage({ embedded = false }: { embedded?: boolean }) {
  const { message } = App.useApp();
  const [params, setParams] = useSearchParams();
  const selectedId = params.get("id");
  const selectBatch = (id: string) => { const next = new URLSearchParams(params); next.set("id", id); setParams(next); };
  const [batches, setBatches] = useState<RegressionBatch[]>([]);
  const [selected, setSelected] = useState<RegressionBatch | null>(null);
  const [metrics, setMetrics] = useState<MetricsRow[]>([]);

  const refresh = useCallback(async () => {
    try {
      setBatches(await regressionApi.list());
      if (selectedId) setSelected(await regressionApi.get(selectedId));
    } catch (e) { message.error(errorMessage(e)); }
  }, [selectedId, message]);

  useEffect(() => {
    const timer = window.setTimeout(() => void refresh(), 0);
    return () => window.clearTimeout(timer);
  }, [refresh]);
  useEffect(() => {
    // 有进行中的批次时每 5 秒刷新
    if (!batches.some(b => b.status === "OPEN") && selected?.status !== "OPEN") return;
    const timer = window.setInterval(() => void refresh(), 5000);
    return () => window.clearInterval(timer);
  }, [batches, selected, refresh]);

  const columns = useMemo(() => [
    { title: "流程 / 测试点", render: (_: unknown, i: BatchItem) => <span>{i.flowId}@{i.flowRevision} · {i.testPointId}</span> },
    { title: "状态", render: (_: unknown, i: BatchItem) => i.state === "DONE"
        ? <Tag color={verdictColor[i.verdict || "INCONCLUSIVE"]}>{verdictText[i.verdict || "INCONCLUSIVE"] || i.verdict}</Tag>
        : <Tag color={itemColor[i.state]}>{i.state}</Tag> },
    { title: "原因", dataIndex: "reason", render: (r: string | null) => r ? <Typography.Text type="secondary">{r}</Typography.Text> : "-" },
    { title: "运行", dataIndex: "runId", render: (r: string | null) => r ? <Link to={`/business-testing/results?runId=${encodeURIComponent(r)}`}>查看报告</Link> : "-" },
  ], []);

  return (
    <Space direction="vertical" style={{ width: "100%" }} size="middle">
      {!embedded && <Typography.Title level={4} style={{ margin: 0 }}>变更回归批次</Typography.Title>}
            <Row gutter={16}>
              <Col xs={24} lg={9}>
                <Card size="small" title="最近批次" extra={<Button size="small" aria-label="刷新回归记录" icon={<ReloadOutlined />} onClick={() => void refresh()} />}>
                  <Table size="small" rowKey="id" pagination={{ pageSize: 10 }} dataSource={batches}
                    onRow={b => ({ onClick: () => selectBatch(b.id), style: { cursor: "pointer", background: b.id === selectedId ? palette.primaryBg : undefined } })}
                    columns={[
                      { title: "创建", dataIndex: "createdAt", render: (t: string, b: RegressionBatch) => <Button type="link" onClick={() => selectBatch(b.id)}>{new Date(t).toLocaleString()}</Button> },
                      { title: "来源", dataIndex: "triggerSource" },
                      { title: "判定", dataIndex: "verdict", render: (v: string) => <Tag color={verdictColor[v]}>{verdictText[v] || v}</Tag> },
                    ]} />
                </Card>
              </Col>
              <Col xs={24} lg={15}>
                {!selected ? <Alert type="info" showIcon message="选择一条回归记录查看结果；新任务从 Agent 发起。" /> : (
                  <Card size="small" title={<Space>批次 <code>{selected.id.slice(0, 8)}</code><Tag color={verdictColor[selected.verdict]}>{verdictText[selected.verdict] || selected.verdict}</Tag></Space>}
                    extra={selected.status === "OPEN" && <Button danger size="small" icon={<StopOutlined />} onClick={() => void regressionApi.cancel(selected.id).then(setSelected).catch(e => message.error(errorMessage(e)))}>取消</Button>}>
                    <Row gutter={12} style={{ marginBottom: 12 }}>
                      <Col span={4}><Statistic title="受影响" value={selected.counts.total} /></Col>
                      <Col span={4}><Statistic title="通过" value={selected.counts.pass} valueStyle={{ color: palette.successText }} /></Col>
                      <Col span={4}><Statistic title="失败" value={selected.counts.fail} valueStyle={{ color: palette.errorText }} /></Col>
                      <Col span={4}><Statistic title="无法判定" value={selected.counts.inconclusive} /></Col>
                      <Col span={4}><Statistic title="跳过/错误" value={selected.counts.skipped + selected.counts.error} /></Col>
                      <Col span={4}><Statistic title="进行中" value={selected.counts.pending + selected.counts.running} /></Col>
                    </Row>
                    <Descriptions size="small" column={2} style={{ marginBottom: 12 }}>
                      <Descriptions.Item label="状态">{selected.status}</Descriptions.Item>
                      <Descriptions.Item label="环境">{selected.environment}</Descriptions.Item>
                      <Descriptions.Item label="版本">{selected.branch} · {short(selected.baseCommitId)} → {short(selected.targetCommitId)}</Descriptions.Item>
                      <Descriptions.Item label="外部引用">{selected.externalRef || "-"}</Descriptions.Item>
                      <Descriptions.Item label="影响分析">{String(selected.impact?.codeImpactStatus ?? "分析中")}</Descriptions.Item>
                      <Descriptions.Item label="回调">{selected.callbackStatus}</Descriptions.Item>
                    </Descriptions>
                    {!!selected.impact?.precision && <><Alert type="info" showIcon message={`固定选例编号：${String(selected.impact.selectionDigest).slice(0,16)}`} description="单项结果来自实际执行；静态设计匹配与运行时代码触达分别记录。" /><PrecisionPreview data={selected.impact.precision as Record<string, unknown>} /></>}
                    {selected.impact?.truncated === true && <Alert type="warning" showIcon message="部分测试尚未执行" description={`确认范围包含 ${String(selected.impact.affectedTestPoints)} 项，本批次达到数量上限，仅安排 ${selected.counts.total} 项。未执行部分不计为通过。`} />}
                    {selected.error && <Alert type="error" showIcon message={selected.error} style={{ marginBottom: 12 }} />}
                    {Array.isArray(selected.impact?.unmappedEndpoints) && (selected.impact!.unmappedEndpoints as string[]).length > 0 && (
                      <Alert type="warning" showIcon style={{ marginBottom: 12 }}
                        message={`有 ${(selected.impact!.unmappedEndpoints as string[]).length} 个入口在初始影响分析时尚无关联用例`}
                        description={(selected.impact!.unmappedEndpoints as string[]).slice(0, 10).join("，")} />
                    )}
                    <Table size="small" rowKey={(i: BatchItem) => `${i.flowId}@${i.flowRevision}#${i.testPointId}`} dataSource={selected.items} columns={columns} pagination={{ pageSize: 20 }} />
                    <Typography.Text type="secondary" style={{ fontSize: 12 }}>点击运行报告查看证据，也可以交给 Agent 诊断失败原因。</Typography.Text>
                  </Card>
                )}
              </Col>
            </Row>
      <Collapse items={[{
          key: "metrics", label: "查看建议采纳统计", children: <MetricsTab rows={metrics} onLoad={async () => {
            try { setMetrics((await regressionApi.metrics(30)).rows); } catch (e) { message.error(errorMessage(e)); }
          }} />,
        },
      ]} />
    </Space>
  );
}

function pct(v: number | null) { return v == null ? "-" : `${Math.round(v * 100)}%`; }

function MetricsTab({ rows, onLoad }: { rows: MetricsRow[]; onLoad: () => Promise<void> }) {
  useEffect(() => { void onLoad(); }, []); // eslint-disable-line react-hooks/exhaustive-deps
  return (
    <Card size="small" title="最近 30 天" extra={<Button size="small" icon={<ReloadOutlined />} onClick={() => void onLoad()} />}>
      <Table size="small" rowKey={r => `${r.kind}:${r.model}`} dataSource={rows} pagination={false} columns={[
        { title: "类型", dataIndex: "kind" },
        { title: "模型", dataIndex: "model", render: (m: string | null) => m || "默认" },
        { title: "调用", render: (_: unknown, r: MetricsRow) => r.generated + r.failed },
        { title: "失败率", dataIndex: "failureRate", render: pct },
        { title: "采纳率", dataIndex: "acceptanceRate", render: pct },
        { title: "P50 / P95 耗时", render: (_: unknown, r: MetricsRow) => r.p50LatencyMs == null ? "-" : `${(r.p50LatencyMs / 1000).toFixed(1)}s / ${((r.p95LatencyMs ?? 0) / 1000).toFixed(1)}s` },
        { title: "主要失败", dataIndex: "failureCodes", render: (c: Record<string, number>) => Object.entries(c).map(([k, v]) => <Tag key={k}>{k} × {v}</Tag>) },
      ]} />
    </Card>
  );
}
