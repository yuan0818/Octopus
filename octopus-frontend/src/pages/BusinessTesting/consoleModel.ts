export const testingSections = [
  { key: 'cases', title: '测试用例', description: '维护业务步骤与预期，审阅建议，管理可运行的版本。' },
  { key: 'results', title: '测试结果', description: '查看单次运行和变更回归的结论、证据与失败原因。' },
  { key: 'apis', title: '接口目录', description: '查询仓库接口，补充外部接口定义。' },
  { key: 'environments', title: '环境与变量', description: '为环境绑定变量组，维护服务地址、环境专属变量与连接凭据。' },
  { key: 'tools', title: '函数与工具', description: '管理扩展工具、可用函数及轮询授权。' },
] as const;
export const testingViews = {
  overview: ['cases', ''], flows: ['cases', ''], scenarios: ['cases', 'versions'], tasks: ['cases', 'suggestions'],
  dsl: ['cases', 'source'], runs: ['results', ''], regressions: ['results', 'batches'],
  operations: ['apis', ''], context: ['environments', ''], extensions: ['tools', ''],
} as const;
export type TestingView = keyof typeof testingViews;
export function testingConsolePath(view: TestingView, search = '') {
  const [section, tab] = testingViews[view];
  const input = new URLSearchParams(search); const params = new URLSearchParams();
  for (const key of ['repository','module','branch','commit','view','flowId','flowRevision','runId','caseTaskId','id','apiSearch','apiSource','apiPage','apiNode','apiExpanded','caseSearch','caseProject','caseApi','caseCategory','caseStatus','casePage','pointId','flowSearch','environment','baseCommit','targetCommit','impactModules','fillTask','taskSearch','taskStatus','taskEnvironment','taskPage']) {
    const value = input.get(key); if (value) params.set(key,value);
  }
  params.delete('view');
  if (tab) params.set('view', tab);
  return `/business-testing/${section}${params.size ? `?${params}` : ''}`;
}
export function resolveTestingView(section = '', search = ''): TestingView | null {
  const tab = new URLSearchParams(search).get('view') || '';
  return (Object.entries(testingViews).find(([key, value]) => key !== 'overview' && value[0] === section && value[1] === tab)?.[0] as TestingView) || null;
}
